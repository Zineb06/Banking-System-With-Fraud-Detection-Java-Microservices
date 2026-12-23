// Load test: how many transfers per second the system accepts, and how fast (see README, "Load test").
//
//   k6 run -e K6_PASSWORD=<LOADTEST_PASSWORD> load-test/transfer-load-test.js
//
// It signs in as loadtest@banking.local, a user kept for tests: never as a demo user, so the
// accounts and transfers it creates do not show up in Alice's (or anyone's) dashboard.
//
// Options (-e NAME=value): GATEWAY_URL, KEYCLOAK_URL, K6_USERNAME, K6_PASSWORD, ACCOUNTS, MAX_RATE
// Before running, raise the limits meant for real users (in .env, then restart):
//   FRAUD_MAX_TRANSACTIONS_PER_MINUTE, GATEWAY_RATE_LIMIT_PER_SECOND, GATEWAY_RATE_LIMIT_BURST
import http from 'k6/http';
import { check, fail } from 'k6';
import { Counter } from 'k6/metrics';

const GATEWAY = __ENV.GATEWAY_URL || 'http://localhost:8080';
const TOKEN_URL = `${__ENV.KEYCLOAK_URL || 'http://localhost:8180'}/realms/banking/protocol/openid-connect/token`;
const USERNAME = __ENV.K6_USERNAME || 'loadtest@banking.local';
const PASSWORD = __ENV.K6_PASSWORD;
const ACCOUNTS = Number(__ENV.ACCOUNTS || 50);
const MAX_RATE = Number(__ENV.MAX_RATE || 400);

const accepted = new Counter('transfers_accepted');

export const options = {
  scenarios: {
    transfers: {
      // a fixed number of new transfers per second, whatever the response time (like real users)
      executor: 'ramping-arrival-rate',
      startRate: 10,
      timeUnit: '1s',
      preAllocatedVUs: 50,
      maxVUs: 1000,
      stages: [
        { target: Math.round(MAX_RATE / 8), duration: '30s' }, // warm-up
        { target: Math.round(MAX_RATE / 4), duration: '1m' },
        { target: Math.round(MAX_RATE / 2), duration: '1m' },
        { target: MAX_RATE, duration: '1m' },
        { target: MAX_RATE, duration: '1m' },
      ],
    },
  },
  // the run "passes" only if under 1% errors and 95% of transfers answer within 500 ms
  thresholds: {
    'http_req_failed{name:transfer}': ['rate<0.01'],
    'http_req_duration{name:transfer}': ['p(95)<500'],
  },
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

function login() {
  const response = http.post(TOKEN_URL, {
    grant_type: 'password', // development only: the banking-app client allows it for tests
    client_id: 'banking-app',
    username: USERNAME,
    password: PASSWORD,
  }, { tags: { name: 'login' } });
  if (response.status !== 200) {
    fail(`login failed (${response.status}): check K6_USERNAME / K6_PASSWORD`);
  }
  const body = response.json();
  return { value: body.access_token, expiresAt: Date.now() + body.expires_in * 1000 };
}

function authHeaders(token) {
  return { headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' } };
}

// runs once: creates the sender/receiver accounts, all owned by the test user
export function setup() {
  if (!PASSWORD) {
    fail('set the password of the load-test user (LOADTEST_PASSWORD in .env): k6 run -e K6_PASSWORD=... load-test/transfer-load-test.js');
  }
  const session = login();
  const token = session.value;
  const run = Date.now();
  const accountNumbers = [];
  for (let i = 0; i < ACCOUNTS; i++) {
    const response = http.post(`${GATEWAY}/api/v1/accounts`, JSON.stringify({
      accountHolderName: `Load Test ${i}`,
      email: `loadtest-${run}-${i}@example.com`,
      phone: '0600000000',
      accountType: 'CURRENT',
      initialDeposit: 1000000000,
    }), Object.assign(authHeaders(token), { tags: { name: 'setup' } }));
    if (response.status !== 201) {
      fail(`could not create account ${i} (${response.status}): ${response.body}`);
    }
    accountNumbers.push(response.json().accountNumber);
  }
  // the virtual users share this token: one login per user would flood Keycloak, not test the bank
  return { accountNumbers, token: session, startedAt: new Date().toISOString() };
}

// every virtual user starts with the token from setup and logs in again only shortly before
// it expires (5 min), so Keycloak sees a few logins, not one per virtual user
let token = null;

export default function (data) {
  if (!token) {
    token = data.token;
  }
  if (Date.now() > token.expiresAt - 30000) {
    token = login();
  }
  const accounts = data.accountNumbers;
  const sender = Math.floor(Math.random() * accounts.length);
  const receiver = (sender + 1 + Math.floor(Math.random() * (accounts.length - 1))) % accounts.length;

  // small amount: far below the "90% of the balance" fraud rule, so no OTP is asked
  const response = http.post(`${GATEWAY}/api/v1/transactions/transfer`, JSON.stringify({
    senderAccountNumber: accounts[sender],
    receiverAccountNumber: accounts[receiver],
    amount: 1,
    description: 'k6 load test',
  }), Object.assign(authHeaders(token.value), { tags: { name: 'transfer' } }));

  if (check(response, { 'transfer accepted (201)': (r) => r.status === 201 })) {
    accepted.add(1);
  }
}

export function teardown(data) {
  console.log(`test started at ${data.startedAt} (UTC): use it in the "completed per second" SQL query of the README`);
}
