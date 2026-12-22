// Redirect-path load test: GET /s/{shortKey} must answer 302 without following it.
import http from 'k6/http';
import { check } from 'k6';
import { textSummary } from 'https://jslib.k6.io/k6-summary/0.1.0/index.js';

const BASE_URL = __ENV.BASE_URL || 'http://host.docker.internal:8080';
const KEYS = parseInt(__ENV.KEYS || '10000', 10);
const SKEW = (__ENV.SKEW || 'zipf').toLowerCase();
const SUMMARY_PATH = __ENV.SUMMARY_PATH || '/results/summary.json';

// Informational targets only: reported in the summary, never fail the run (k6 thresholds would set exit code 99).
const TARGET_P95_MS = 50;
const TARGET_FAIL_RATE = 0.01;

if (!['zipf', 'uniform'].includes(SKEW)) throw new Error(`SKEW must be zipf or uniform, got ${SKEW}`);
if (!(KEYS >= 1 && KEYS <= 99999)) throw new Error(`KEYS must be 1..99999, got ${__ENV.KEYS}`);

export const options = {
  vus: parseInt(__ENV.VUS || '50', 10),
  duration: __ENV.DURATION || '60s',
  maxRedirects: 0,
  summaryTrendStats: ['min', 'med', 'avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

// Must match seed.sql: 'lt' + 5-digit zero-padded number.
function key(n) {
  return 'lt' + String(n).padStart(5, '0');
}

// zipf-like: 80% of requests hit the hottest 1% of keys, the rest spread over all keys.
const HOT = Math.max(1, Math.floor(KEYS / 100));
function pick() {
  const pool = SKEW === 'zipf' && Math.random() < 0.8 ? HOT : KEYS;
  return 1 + Math.floor(Math.random() * pool);
}

export default function () {
  const res = http.get(`${BASE_URL}/s/${key(pick())}`, { redirects: 0, tags: { name: '/s/{shortKey}' } });
  check(res, { 'status is 302': (r) => r.status === 302 });
}

export function handleSummary(data) {
  const p95 = data.metrics.http_req_duration.values['p(95)'];
  const failRate = data.metrics.checks ? 1 - data.metrics.checks.values.rate : 1;
  const verdict = (ok) => (ok ? 'met' : 'missed');
  const info =
    `\nInformational targets (do not fail the run):\n` +
    `  p95 < ${TARGET_P95_MS}ms: ${verdict(p95 < TARGET_P95_MS)} (${p95.toFixed(2)}ms)\n` +
    `  non-302 rate < ${TARGET_FAIL_RATE * 100}%: ${verdict(failRate < TARGET_FAIL_RATE)} (${(failRate * 100).toFixed(3)}%)\n` +
    `  config: SKEW=${SKEW} KEYS=${KEYS} VUS=${options.vus} DURATION=${options.duration}\n`;
  return {
    stdout: textSummary(data, { indent: ' ', enableColors: true }) + info,
    [SUMMARY_PATH]: JSON.stringify(data, null, 2),
  };
}
