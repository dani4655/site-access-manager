// Morning-rush burst against the fictional Helios load dataset.
// Login is POST /api/v1/auth/login. Later calls send the JWT.
//
// Full run (local measurement):  k6 run perf/morning-rush.js
// CI smoke:                       K6_SMOKE=1 k6 run perf/morning-rush.js
//
// Thresholds:
//   check-in p95 < 500ms. A guard waiting at the gate should get a decision
//   inside half a second at the 95th percentile, including on a shared CI runner.
//   The local numbers in docs/performance.md are the tighter measurement.
//   http_req_failed < 1%. A stored DENIED decision is HTTP 200 and is not an error.

import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';
import { SharedArray } from 'k6/data';
import { Counter } from 'k6/metrics';

const baseUrl = __ENV.K6_BASE_URL || 'http://localhost:8080';
const smoke = __ENV.K6_SMOKE === '1';

const permits = new SharedArray('permits', () => {
  const fixture = JSON.parse(open('./fixtures/morning-rush.json'));
  return fixture.permits;
});

const fixtureMeta = JSON.parse(open('./fixtures/morning-rush.json'));

const admitted = new Counter('checkins_admitted');
const denied = new Counter('checkins_denied');

export const options = {
  scenarios: {
    morning_rush: smoke
      ? {
          executor: 'shared-iterations',
          vus: 8,
          iterations: 200,
          maxDuration: '45s',
        }
      : {
          executor: 'shared-iterations',
          vus: 30,
          iterations: 4000,
          maxDuration: '3m',
        },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    checks: ['rate>0.99'],
    // Half a second at p95 is the fail line. Local numbers are in docs/performance.md.
    'http_req_duration{op:checkin}': ['p(95)<500'],
    // Recorded so the summary keeps roster and expiring latency. Not the fail line.
    'http_req_duration{op:roster}': ['p(95)<30000'],
    'http_req_duration{op:expiring}': ['p(95)<30000'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const login = http.post(
    `${baseUrl}/api/v1/auth/login`,
    JSON.stringify({ username: fixtureMeta.username, password: fixtureMeta.password }),
    { headers: { 'Content-Type': 'application/json' }, tags: { op: 'login' }, timeout: '30s' },
  );
  if (login.status !== 200) {
    throw new Error(`JWT login failed: ${login.status} ${login.body}`);
  }
  return { token: login.json('accessToken'), siteId: fixtureMeta.siteId };
}

export default function (data) {
  const headers = {
    Authorization: `Bearer ${data.token}`,
    'Content-Type': 'application/json',
  };
  const i = exec.scenario.iterationInTest;
  const roll = i % 10;
  if (roll === 8) {
    const res = http.get(`${baseUrl}/api/v1/sites/${data.siteId}/on-site`, {
      headers,
      tags: { op: 'roster' },
      timeout: '30s',
    });
    check(res, { 'roster 200': (r) => r.status === 200 });
    return;
  }
  if (roll === 9) {
    const res = http.get(
      `${baseUrl}/api/v1/permits/expiring?siteId=${data.siteId}&withinHours=48`,
      { headers, tags: { op: 'expiring' }, timeout: '30s' },
    );
    check(res, { 'expiring 200': (r) => r.status === 200 });
    return;
  }
  // 8 of every 10 iterations are check-ins. Number them so each permit is used once.
  const checkinOrdinal = Math.floor(i / 10) * 8 + (i % 10);
  const permit = permits[checkinOrdinal % permits.length];
  const res = http.post(
    `${baseUrl}/api/v1/gates/check-in`,
    JSON.stringify({
      permitReference: permit.reference,
      gateName: 'Gate A',
      zoneId: permit.zoneId,
    }),
    { headers, tags: { op: 'checkin' }, timeout: '30s' },
  );
  check(res, {
    'check-in 200': (r) => r.status === 200,
    'check-in outcome': (r) => {
      try {
        return typeof r.json('outcome') === 'string';
      } catch (e) {
        return false;
      }
    },
  });
  if (res.status === 200) {
    const outcome = res.json('outcome');
    if (outcome === 'CHECKED_IN') {
      admitted.add(1);
    } else if (outcome === 'DENIED') {
      denied.add(1);
    }
  }
}

export function handleSummary(data) {
  const lines = [
    `http_reqs count=${metric(data, 'http_reqs', 'count')} rate=${metric(data, 'http_reqs', 'rate')}`,
    `http_req_failed rate=${metric(data, 'http_req_failed', 'rate')}`,
    `checkin p50=${metric(data, 'http_req_duration{op:checkin}', 'med')} p95=${metric(data, 'http_req_duration{op:checkin}', 'p(95)')} p99=${metric(data, 'http_req_duration{op:checkin}', 'p(99)')}`,
    `roster p50=${metric(data, 'http_req_duration{op:roster}', 'med')} p95=${metric(data, 'http_req_duration{op:roster}', 'p(95)')}`,
    `expiring p50=${metric(data, 'http_req_duration{op:expiring}', 'med')} p95=${metric(data, 'http_req_duration{op:expiring}', 'p(95)')}`,
    `checkins_admitted=${metric(data, 'checkins_admitted', 'count')} checkins_denied=${metric(data, 'checkins_denied', 'count')}`,
  ];
  return {
    'perf/results/k6-summary.json': JSON.stringify(data, null, 2),
    stdout: lines.join('\n') + '\n',
  };
}

function metric(data, name, field) {
  const metric = data.metrics[name];
  if (!metric || metric.values[field] === undefined) {
    return 'n/a';
  }
  return metric.values[field];
}
