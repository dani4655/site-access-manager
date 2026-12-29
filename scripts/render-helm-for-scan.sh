#!/usr/bin/env bash
# Render the Helm chart twice so Trivy can scan both the demo stack and a
# production install that supplies the required secrets.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CHART="${ROOT}/charts/site-access-manager"
OUT="${1:-/tmp/helm-scan}"

mkdir -p "${OUT}"

helm template site-access "${CHART}" \
  -f "${CHART}/values-kind-demo.yaml" \
  > "${OUT}/demo.yaml"

helm template site-access "${CHART}" \
  --set secrets.jwtSecret=ci-scan-secret-key-32-characters-min \
  --set secrets.auditHmacKey=ci-scan-audit-hmac-key-not-a-secret \
  --set secrets.datasourceUrl=jdbc:postgresql://db:5432/siteaccess \
  --set secrets.datasourceUsername=siteaccess \
  --set secrets.datasourcePassword=siteaccess \
  > "${OUT}/prod.yaml"
