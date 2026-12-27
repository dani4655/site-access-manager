#!/usr/bin/env bash
# Build the API image, install the Helm chart on kind, run a smoke flow,
# then measure HTTP traffic across a rolling restart.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CLUSTER_NAME="${CLUSTER_NAME:-site-access}"
NAMESPACE="${NAMESPACE:-site-access}"
RELEASE="${RELEASE:-site-access}"
IMAGE="${IMAGE:-site-access-manager:kind}"
CHART="${ROOT}/charts/site-access-manager"
VALUES="${CHART}/values-kind-demo.yaml"
LOCAL_PORT="${LOCAL_PORT:-18080}"
BASE_URL="http://127.0.0.1:${LOCAL_PORT}"
KEEP_CLUSTER="${KEEP_CLUSTER:-0}"

need() {
  command -v "$1" >/dev/null 2>&1 || {
    echo "missing required command: $1" >&2
    exit 1
  }
}

cleanup() {
  if [[ -n "${PORT_FORWARD_PID:-}" ]]; then
    kill "${PORT_FORWARD_PID}" >/dev/null 2>&1 || true
  fi
  if [[ -n "${TRAFFIC_PID:-}" ]]; then
    kill "${TRAFFIC_PID}" >/dev/null 2>&1 || true
  fi
  if [[ "${KEEP_CLUSTER}" != "1" ]]; then
    kind delete cluster --name "${CLUSTER_NAME}" >/dev/null 2>&1 || true
  fi
}

json_get() {
  local body="$1"
  local path="$2"
  python3 -c 'import json,sys; data=json.load(sys.stdin); path=sys.argv[1].split(".");
cur=data
for key in path:
    cur=cur[int(key)] if key.isdigit() else cur[key]
print(cur)' "${path}" <<<"${body}"
}

login() {
  local username="$1"
  curl -fsS -X POST "${BASE_URL}/api/v1/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"${username}\",\"password\":\"Demo#Access1\"}"
}

auth_json() {
  local token="$1"
  local method="$2"
  local url="$3"
  local payload="${4:-}"
  if [[ -n "${payload}" ]]; then
    curl -fsS -X "${method}" "${BASE_URL}${url}" \
      -H "Authorization: Bearer ${token}" \
      -H 'Content-Type: application/json' \
      -d "${payload}"
  else
    curl -fsS -X "${method}" "${BASE_URL}${url}" \
      -H "Authorization: Bearer ${token}"
  fi
}

wait_for_http() {
  local url="$1"
  for _ in $(seq 1 90); do
    if curl -fsS "${url}" >/dev/null 2>&1; then
      return 0
    fi
    sleep 2
  done
  echo "timed out waiting for ${url}" >&2
  return 1
}

helm_lint() {
  echo "== helm lint =="
  helm lint "${CHART}"
  helm lint "${CHART}" -f "${VALUES}"
  if helm template "${RELEASE}" "${CHART}" >/dev/null 2>/tmp/helm-required.err; then
    echo "default values rendered without required secrets" >&2
    exit 1
  fi
  grep -q "secrets.jwtSecret is required outside demo mode" /tmp/helm-required.err
  helm template "${RELEASE}" "${CHART}" -f "${VALUES}" >/dev/null
}

create_cluster() {
  echo "== kind cluster =="
  if ! kind get clusters | grep -qx "${CLUSTER_NAME}"; then
    kind create cluster --name "${CLUSTER_NAME}" --config "${ROOT}/scripts/kind-config.yaml" --wait 120s
  fi
  kubectl cluster-info --context "kind-${CLUSTER_NAME}" >/dev/null
}

# kind load docker-image runs ctr import --all-platforms. On GitHub Actions
# runners with Docker's containerd image store, a multi-arch tag can name
# platform manifests that were never pulled, and import fails with
# "content digest ... not found". Save a linux/amd64 archive instead.
load_amd64_archive() {
  local image="$1"
  local archive
  archive="$(mktemp --suffix=.tar)"
  docker save --platform linux/amd64 "${image}" -o "${archive}"
  kind load image-archive "${archive}" --name "${CLUSTER_NAME}"
  rm -f "${archive}"
}

pull_and_load() {
  local image="$1"
  docker pull --platform linux/amd64 "${image}"
  load_amd64_archive "${image}"
}

build_app_image() {
  if docker buildx version >/dev/null 2>&1; then
    docker buildx build --load --platform linux/amd64 --provenance=false --sbom=false \
      -t "${IMAGE}" "${ROOT}"
  else
    docker build --platform linux/amd64 -t "${IMAGE}" "${ROOT}"
  fi
}

build_and_load() {
  echo "== build and load images =="
  build_app_image
  load_amd64_archive "${IMAGE}"
  # kind nodes in some environments cannot reach Docker Hub. Load the demo
  # dependencies from the host daemon so the cluster does not sit in ImagePullBackOff.
  pull_and_load postgres:16-alpine
  pull_and_load redis:7-alpine
  pull_and_load redpandadata/redpanda:v24.3.6
}

install_chart() {
  echo "== helm install =="
  kubectl get namespace "${NAMESPACE}" >/dev/null 2>&1 || kubectl create namespace "${NAMESPACE}"
  helm upgrade --install "${RELEASE}" "${CHART}" \
    --namespace "${NAMESPACE}" \
    --values "${VALUES}" \
    --wait \
    --timeout 8m
  kubectl -n "${NAMESPACE}" wait --for=condition=Available deployment/postgresql --timeout=180s
  kubectl -n "${NAMESPACE}" wait --for=condition=Available deployment/redis --timeout=180s
  kubectl -n "${NAMESPACE}" wait --for=condition=Available deployment/kafka --timeout=180s
  kubectl -n "${NAMESPACE}" wait --for=condition=Available "deployment/${RELEASE}-site-access-manager" --timeout=300s
  kubectl -n "${NAMESPACE}" wait --for=condition=Ready pod \
    -l app.kubernetes.io/name=site-access-manager,app.kubernetes.io/instance="${RELEASE}" \
    --timeout=300s
  local ready
  ready="$(kubectl -n "${NAMESPACE}" get pods \
    -l app.kubernetes.io/name=site-access-manager,app.kubernetes.io/instance="${RELEASE}" \
    --field-selector=status.phase=Running \
    -o jsonpath='{range .items[*]}{.status.conditions[?(@.type=="Ready")].status}{"\n"}{end}' \
    | grep -c True || true)"
  echo "ready_api_pods=${ready}"
  if [[ "${ready}" -lt 2 ]]; then
    kubectl -n "${NAMESPACE}" get pods -o wide
    echo "expected 2 ready API pods" >&2
    exit 1
  fi
}

start_port_forward() {
  kubectl -n "${NAMESPACE}" port-forward "svc/${RELEASE}-site-access-manager" "${LOCAL_PORT}:8080" \
    >/tmp/site-access-port-forward.log 2>&1 &
  PORT_FORWARD_PID=$!
  wait_for_http "${BASE_URL}/actuator/health/readiness"
}

smoke_flow() {
  echo "== smoke flow: login -> create entry permit -> check-in =="
  local suffix host_token manager_token guard_token visitor_id permit_id permit_ref check_in
  suffix="$(date +%s)"

  host_token="$(json_get "$(login host)" accessToken)"
  visitor_id="$(json_get "$(auth_json "${host_token}" POST /api/v1/people "{
    \"personType\":\"VISITOR\",
    \"fullName\":\"Smoke Visitor ${suffix}\",
    \"email\":\"smoke.visitor.${suffix}@example.com\",
    \"company\":\"Example Vendors\",
    \"documentId\":\"DOC-SMOKE-${suffix}\"
  }")" id)"

  manager_token="$(json_get "$(login manager)" accessToken)"
  auth_json "${manager_token}" POST "/api/v1/people/${visitor_id}/trainings" "{
    \"trainingCode\":\"SITE_INDUCTION\",
    \"completedOn\":\"$(date -u -d '3 days ago' +%F)\",
    \"validUntil\":\"$(date -u -d '30 days' +%F)\",
    \"certificateRef\":\"IND-SMOKE-${suffix}\"
  }" >/dev/null

  local valid_from valid_until
  valid_from="$(date -u -d '5 minutes ago' +%Y-%m-%dT%H:%M:%SZ)"
  valid_until="$(date -u -d '6 hours' +%Y-%m-%dT%H:%M:%SZ)"
  local permit
  permit="$(auth_json "${host_token}" POST /api/v1/permits "{
    \"siteId\":1,
    \"subjectId\":${visitor_id},
    \"hostId\":3,
    \"purpose\":\"Install a metrology cabinet\",
    \"validFrom\":\"${valid_from}\",
    \"validUntil\":\"${valid_until}\",
    \"zoneIds\":[1]
  }")"
  permit_id="$(json_get "${permit}" id)"
  permit_ref="$(json_get "${permit}" reference)"

  auth_json "${manager_token}" POST "/api/v1/permits/${permit_id}/approve" \
    '{"note":"Induction covers the visit"}' >/dev/null

  guard_token="$(json_get "$(login guard)" accessToken)"
  check_in="$(auth_json "${guard_token}" POST /api/v1/gates/check-in "{
    \"permitReference\":\"${permit_ref}\",
    \"gateName\":\"Gate A\",
    \"zoneId\":1
  }")"
  local outcome
  outcome="$(json_get "${check_in}" outcome)"
  echo "smoke_permit=${permit_ref} check_in=${outcome}"
  if [[ "${outcome}" != "CHECKED_IN" ]]; then
    echo "${check_in}" >&2
    exit 1
  fi
}

rolling_restart() {
  echo "== rolling restart under load =="
  local client=rollout-client
  local counts_file=/tmp/site-access-rollout-counts
  kubectl -n "${NAMESPACE}" delete pod "${client}" --ignore-not-found --wait=true >/dev/null
  kubectl -n "${NAMESPACE}" run "${client}" \
    --image="${IMAGE}" \
    --image-pull-policy=Never \
    --restart=Never \
    --command -- sleep 600
  kubectl -n "${NAMESPACE}" wait --for=condition=Ready "pod/${client}" --timeout=60s

  # Drive traffic at the ClusterIP Service so the measurement follows Endpoints,
  # not a kubectl port-forward that dies with one selected pod.
  kubectl -n "${NAMESPACE}" exec "${client}" -- sh -c "
    total=0
    failed=0
    while [ ! -f /tmp/stop ]; do
      total=\$((total + 1))
      if ! curl -fsS -o /dev/null http://${RELEASE}-site-access-manager:8080/actuator/health/readiness; then
        failed=\$((failed + 1))
      fi
      printf 'total_requests=%s\nfailed_requests=%s\n' \"\$total\" \"\$failed\" > /tmp/counts
      sleep 0.1
    done
  " &
  TRAFFIC_PID=$!
  sleep 1

  local started ended duration
  started="$(date +%s)"
  kubectl -n "${NAMESPACE}" rollout restart "deployment/${RELEASE}-site-access-manager"
  kubectl -n "${NAMESPACE}" rollout status "deployment/${RELEASE}-site-access-manager" --timeout=300s
  ended="$(date +%s)"
  duration=$((ended - started))

  kubectl -n "${NAMESPACE}" exec "${client}" -- touch /tmp/stop
  wait "${TRAFFIC_PID}" || true
  TRAFFIC_PID=""
  kubectl -n "${NAMESPACE}" exec "${client}" -- cat /tmp/counts >"${counts_file}"
  kubectl -n "${NAMESPACE}" delete pod "${client}" --wait=false >/dev/null

  # shellcheck disable=SC1090
  source "${counts_file}"
  echo "total_requests=${total_requests}"
  echo "failed_requests=${failed_requests}"
  echo "rollout_duration_seconds=${duration}"
  if [[ "${failed_requests}" -ne 0 ]]; then
    echo "rolling restart dropped ${failed_requests} readiness requests" >&2
    exit 1
  fi
}

main() {
  need docker
  need kind
  need kubectl
  need helm
  need curl
  need python3
  trap cleanup EXIT

  helm_lint
  create_cluster
  build_and_load
  install_chart
  start_port_forward
  smoke_flow
  rolling_restart
}

main "$@"
