// Fills the running stack with a realistic demo: two customers and three months of everyday banking.
//
//   node scripts/seed-demo-data.mjs           creates the demo data (does nothing if it is already there)
//   node scripts/seed-demo-data.mjs --reset   backs up the databases, removes the demo data only, creates it again
//
// - Alice Demo (alice@example.com): a current account and a savings account
// - Bob Martin (bob.martin@example.com): a current account; Alice shares a flat with him
// - 20 everyday transfers (rent share, groceries, bills, savings, gifts, refunds) and one transfer the
//   fraud check flagged: its OTP was never entered, so it expired and the money was refunded
//
// Everything goes through the real API (Keycloak tokens, gateway), so balances, Kafka events, the fraud
// saga and the audit trail stay consistent. Afterwards the dates are moved back with SQL so the history
// spreads over the last three months. Transfers are paced and ordered to respect the fraud rules
// (velocity, amount compared with the running average, share of the balance), checked before sending.
//
// Needs: the stack running (docker compose --profile app up -d), Node.js 18+, and in .env
// DEMO_CUSTOMER_PASSWORD and DEMO_BOB_PASSWORD (users missing from Keycloak: node scripts/keycloak-add-users.mjs).
import { backupDatabases } from './backup-databases.mjs';
import { fail, hasFlag, q, readEnv, redis, required, sql } from './lib/stack.mjs';

const env = readEnv();
const GATEWAY = (env.GATEWAY_URL || 'http://localhost:8080').replace(/\/$/, '');
const KEYCLOAK = (env.KEYCLOAK_URL || 'http://localhost:8180').replace(/\/$/, '');

// fraud rules of fraud-detection-service (application.yaml): keep the seed below them
const MAX_PER_MINUTE = 4; // the limit is 5 a minute per sender: stay one below
const AMOUNT_MULTIPLIER = 5;
const MAX_BALANCE_SHARE = 0.9;

const USERS = {
  alice: { username: 'alice@example.com', password: () => required(env, 'DEMO_CUSTOMER_PASSWORD') },
  bob: { username: 'bob.martin@example.com', password: () => required(env, 'DEMO_BOB_PASSWORD') },
};

// the demo accounts are recognised by their email (an account email is unique)
const ACCOUNTS = {
  aliceCurrent: { user: 'alice', name: 'Alice Demo', email: 'alice@example.com', phone: '0612345678',
    type: 'CURRENT', deposit: '5800.00', openedAt: '2026-09-22 10:15:00' },
  aliceSavings: { user: 'alice', name: 'Alice Demo', email: 'alice+savings@example.com', phone: '0612345678',
    type: 'SAVINGS', deposit: '18500.00', openedAt: '2026-09-22 10:18:00' },
  bobCurrent: { user: 'bob', name: 'Bob Martin', email: 'bob.martin@example.com', phone: '0698765432',
    type: 'CURRENT', deposit: '2950.00', openedAt: '2026-09-23 16:40:00' },
};

// [date, from, to, amount, description]; the savings move comes the day before the rent so the
// rent never exceeds 5x the running average of Alice's transfers
const TRANSFERS = [
  ['2026-09-27 09:12:00', 'aliceCurrent', 'aliceSavings', '300.00', 'Monthly savings'],
  ['2026-09-28 08:30:00', 'aliceCurrent', 'bobCurrent', '650.00', 'Rent share - October'],
  ['2026-10-04 18:47:00', 'bobCurrent', 'aliceCurrent', '38.40', 'Groceries at Carrefour - my half'],
  ['2026-10-11 22:05:00', 'aliceCurrent', 'bobCurrent', '42.50', 'Dinner at Le Petit Bistro'],
  ['2026-10-15 07:55:00', 'aliceCurrent', 'bobCurrent', '61.20', 'Electricity bill - October share'],
  ['2026-10-24 21:30:00', 'bobCurrent', 'aliceCurrent', '25.00', 'Cinema tickets'],
  ['2026-10-27 09:05:00', 'aliceCurrent', 'aliceSavings', '300.00', 'Monthly savings'],
  ['2026-10-28 08:31:00', 'aliceCurrent', 'bobCurrent', '650.00', 'Rent share - November'],
  ['2026-11-03 19:20:00', 'aliceCurrent', 'bobCurrent', '54.90', 'Groceries - weekly shop'],
  ['2026-11-09 12:14:00', 'bobCurrent', 'aliceCurrent', '120.00', 'Refund - concert tickets'],
  ['2026-11-14 07:58:00', 'aliceCurrent', 'bobCurrent', '61.20', 'Electricity bill - November share'],
  ['2026-11-21 10:40:00', 'aliceCurrent', 'bobCurrent', '80.00', 'Happy birthday Bob!'],
  ['2026-11-22 17:03:00', 'bobCurrent', 'aliceCurrent', '46.75', 'Groceries - my half'],
  ['2026-11-27 09:02:00', 'aliceCurrent', 'aliceSavings', '300.00', 'Monthly savings'],
  ['2026-11-28 08:29:00', 'aliceCurrent', 'bobCurrent', '650.00', 'Rent share - December'],
  ['2026-12-05 18:15:00', 'aliceCurrent', 'bobCurrent', '58.30', 'Groceries - weekly shop'],
  ['2026-12-12 08:02:00', 'aliceCurrent', 'bobCurrent', '61.20', 'Electricity bill - December share'],
  ['2026-12-13 23:10:00', 'bobCurrent', 'aliceCurrent', '32.00', 'Pizza night - my share'],
  ['2026-12-17 20:45:00', 'aliceCurrent', 'bobCurrent', '120.00', 'Christmas present'],
  ['2026-12-19 11:20:00', 'bobCurrent', 'aliceCurrent', '18.60', 'Coffee and croissants'],
].map(([at, from, to, amount, description]) => ({ at, from, to, amount, description, flagged: false }));

// more than 90% of the savings balance: the fraud check asks for an OTP, nobody enters it, it expires
// and the saga refunds the money. Last, so it does not affect the averages of the transfers above.
TRANSFERS.push({ at: '2026-12-20 14:37:00', from: 'aliceSavings', to: 'bobCurrent', amount: '18000.00',
  description: 'Urgent - please send today', flagged: true });

// ---------------------------------------------------------------------------------------------

const cents = (amount) => Math.round(Number(amount) * 100);
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** replays the amount and balance rules on the plan, before anything is sent */
function checkPlanAgainstFraudRules() {
  const balance = Object.fromEntries(Object.entries(ACCOUNTS).map(([key, a]) => [key, cents(a.deposit)]));
  const average = {}; // fraud:avg_amount, in cents: (average + amount) / 2 after each transfer
  for (const t of TRANSFERS) {
    const amount = cents(t.amount);
    let reason = null;
    if (average[t.from] !== undefined && amount > average[t.from] * AMOUNT_MULTIPLIER) {
      reason = `more than ${AMOUNT_MULTIPLIER}x the average (${(average[t.from] / 100).toFixed(2)})`;
    } else if (amount > balance[t.from] * MAX_BALANCE_SHARE) {
      reason = `more than ${MAX_BALANCE_SHARE * 100}% of the balance (${(balance[t.from] / 100).toFixed(2)})`;
    }
    average[t.from] = average[t.from] === undefined ? amount : Math.round((average[t.from] + amount) / 2);
    if (Boolean(reason) !== t.flagged) {
      fail(`the plan breaks the fraud rules at ${t.at} "${t.description}": `
        + (reason ? `it would be flagged (${reason})` : 'it should be flagged but would not be'));
    }
    if (amount > balance[t.from]) fail(`not enough money for ${t.at} "${t.description}"`);
    if (!t.flagged) { // a flagged transfer is refunded
      balance[t.from] -= amount;
      balance[t.to] += amount;
    }
  }
  return balance;
}

// --- API -------------------------------------------------------------------------------------

const sessions = {};

async function token(user) {
  const session = sessions[user];
  if (session && Date.now() < session.expiresAt - 30_000) return session.value;
  let response;
  try {
    response = await fetch(`${KEYCLOAK}/realms/banking/protocol/openid-connect/token`, {
      method: 'POST',
      body: new URLSearchParams({ grant_type: 'password', client_id: 'banking-app',
        username: USERS[user].username, password: USERS[user].password() }),
    });
  } catch (error) {
    fail(`cannot reach Keycloak at ${KEYCLOAK} (${error.cause?.code || error.message}): is the stack running?`);
  }
  if (!response.ok) {
    fail(`${USERS[user].username} cannot sign in (${response.status}). Is the user in Keycloak? `
      + 'Run node scripts/keycloak-add-users.mjs, and check the password in .env');
  }
  const body = await response.json();
  sessions[user] = { value: body.access_token, expiresAt: Date.now() + body.expires_in * 1000 };
  return body.access_token;
}

async function api(user, method, path, body) {
  let response;
  try {
    response = await fetch(`${GATEWAY}${path}`, {
      method,
      headers: { Authorization: `Bearer ${await token(user)}`, ...(body ? { 'Content-Type': 'application/json' } : {}) },
      body: body ? JSON.stringify(body) : undefined,
    });
  } catch (error) {
    fail(`cannot reach the gateway at ${GATEWAY} (${error.cause?.code || error.message}): is the stack running?`);
  }
  const text = await response.text();
  if (!response.ok) fail(`${method} ${path} answered ${response.status}: ${text}`);
  return text ? JSON.parse(text) : null;
}

/** waits until the saga has finished with the transfer (or it waits for an OTP) */
async function waitForTransfer(user, id, expected) {
  const deadline = Date.now() + 90_000;
  while (Date.now() < deadline) {
    const { status } = await api(user, 'GET', `/api/v1/transactions/${id}`);
    if (status === expected) return;
    if (!['PENDING', 'PROCESSING'].includes(status)) {
      fail(`transfer ${id} ended ${status}, expected ${expected}: check the fraud-detection-service logs`);
    }
    await sleep(500);
  }
  fail(`transfer ${id} is still not ${expected} after 90 s: are Kafka and the fraud-detection-service running?`);
}

// velocity rule: never more than MAX_PER_MINUTE transfers from one account in 61 seconds
const sentAt = {};
async function respectVelocity(account) {
  const recent = (sentAt[account] || []).filter((time) => Date.now() - time < 61_000);
  if (recent.length >= MAX_PER_MINUTE) {
    const wait = 61_000 - (Date.now() - recent[0]);
    process.stdout.write(`    (pausing ${Math.ceil(wait / 1000)} s to respect the velocity rule)\n`);
    await sleep(wait);
  }
  sentAt[account] = [...recent, Date.now()].slice(-MAX_PER_MINUTE);
}

// --- demo data in the databases --------------------------------------------------------------

const demoEmails = Object.values(ACCOUNTS).map((a) => q(a.email)).join(', ');

function existingDemoAccounts() {
  return sql(`SELECT account_number, email FROM account_db.accounts WHERE email IN (${demoEmails});`);
}

function removeDemoData() {
  const accountNumbers = existingDemoAccounts().map(([number]) => number);
  if (accountNumbers.length === 0) return;
  const numbers = accountNumbers.map(q).join(', ');
  const transactionIds = sql(`SELECT id FROM transaction_db.transactions
    WHERE sender_account_number IN (${numbers}) OR receiver_account_number IN (${numbers});`).map(([id]) => id);
  const resources = [...accountNumbers, ...transactionIds].map(q).join(', ');
  sql(`START TRANSACTION;
    DELETE FROM audit_db.audit_events WHERE resource_id IN (${resources});
    DELETE FROM transaction_db.transactions WHERE sender_account_number IN (${numbers})
      OR receiver_account_number IN (${numbers});
    DELETE FROM account_db.accounts WHERE account_number IN (${numbers});
    COMMIT;`);
  for (const number of accountNumbers) redis('DEL', `fraud:velocity${number}`, `fraud:avg_amount${number}`);
  for (const id of transactionIds) redis('DEL', `verification otp : ${id}`, `verification otp attempts : ${id}`);
  console.log(`removed the demo data: ${accountNumbers.length} accounts, ${transactionIds.length} transfers`);
}

/** moves a transfer, and its audit events, from when it really happened to its planned date */
function backdateTransfer(id, at) {
  sql(`SET @shift = TIMESTAMPDIFF(MICROSECOND,
      (SELECT created_at FROM transaction_db.transactions WHERE id = ${q(id)}), ${q(at)});
    UPDATE audit_db.audit_events SET occurred_at = occurred_at + INTERVAL @shift MICROSECOND,
      received_at = received_at + INTERVAL @shift MICROSECOND WHERE resource_id = ${q(id)};
    UPDATE transaction_db.transactions SET
      failure_reason = REGEXP_REPLACE(failure_reason, 'at : [0-9T:.-]+$',
        CONCAT('at : ', DATE_FORMAT(COALESCE(completed_at, created_at + INTERVAL 5 MINUTE)
          + INTERVAL @shift MICROSECOND, '%Y-%m-%dT%H:%i:%s'))),
      completed_at = completed_at + INTERVAL @shift MICROSECOND,
      created_at = created_at + INTERVAL @shift MICROSECOND
    WHERE id = ${q(id)};`);
}

function backdateAccount(accountNumber, openedAt, lastActivity) {
  sql(`SET @shift = TIMESTAMPDIFF(MICROSECOND,
      (SELECT created_at FROM account_db.accounts WHERE account_number = ${q(accountNumber)}), ${q(openedAt)});
    UPDATE audit_db.audit_events SET occurred_at = occurred_at + INTERVAL @shift MICROSECOND,
      received_at = received_at + INTERVAL @shift MICROSECOND
      WHERE resource_id = ${q(accountNumber)} AND action = 'ACCOUNT_CREATED';
    UPDATE account_db.accounts SET created_at = ${q(openedAt)}, updated_at = ${q(lastActivity)}
      WHERE account_number = ${q(accountNumber)};`);
}

// --- main ------------------------------------------------------------------------------------

const expectedBalances = checkPlanAgainstFraudRules();

const existing = existingDemoAccounts();
if (existing.length > 0 && !hasFlag('--reset')) {
  console.log(`the demo data is already there (${existing.length} demo accounts): nothing done.`);
  console.log('To create it again: node scripts/seed-demo-data.mjs --reset');
  process.exit(0);
}
await token('alice');
await token('bob'); // both users can sign in before anything changes
if (existing.length > 0) {
  backupDatabases();
  removeDemoData();
}

console.log('opening the accounts');
const numbers = {};
for (const [key, a] of Object.entries(ACCOUNTS)) {
  const account = await api(a.user, 'POST', '/api/v1/accounts', {
    accountHolderName: a.name, email: a.email, phone: a.phone, accountType: a.type, initialDeposit: a.deposit,
  });
  numbers[key] = account.accountNumber;
  console.log(`  ${a.name.padEnd(11)} ${a.type.padEnd(8)} ${account.accountNumber}  ${a.deposit}`);
}

console.log(`sending ${TRANSFERS.length} transfers (paced for the fraud rules, a few minutes)`);
const done = [];
for (const [index, t] of TRANSFERS.entries()) {
  const user = ACCOUNTS[t.from].user;
  await respectVelocity(t.from);
  const transfer = await api(user, 'POST', '/api/v1/transactions/transfer', {
    senderAccountNumber: numbers[t.from], receiverAccountNumber: numbers[t.to],
    amount: t.amount, description: t.description,
  });
  if (t.flagged) {
    await waitForTransfer(user, transfer.id, 'PENDING_VERIFICATION');
    // the OTP was emailed (see Mailpit); nobody enters it: make it expire now instead of in 5 minutes
    const otpKey = `verification otp : ${transfer.id}`;
    for (let i = 0; i < 40 && redis('EXISTS', otpKey) !== '1'; i++) await sleep(250);
    redis('DEL', otpKey);
    // the customer comes back too late: the expired OTP cancels the transfer and the saga refunds it
    await api(user, 'POST', `/api/v1/transactions/${transfer.id}/verify?otp=000000`);
    await waitForTransfer(user, transfer.id, 'FLAGGED');
  } else {
    await waitForTransfer(user, transfer.id, 'COMPLETED');
  }
  done.push({ id: transfer.id, at: t.at });
  console.log(`  ${String(index + 1).padStart(2)}. ${t.at.slice(0, 10)}  ${t.amount.padStart(9)}  `
    + `${t.description}${t.flagged ? '   -> flagged, OTP expired, refunded' : ''}`);
}

console.log('moving the dates back over the last three months');
for (const { id, at } of done) backdateTransfer(id, at);
for (const [key, a] of Object.entries(ACCOUNTS)) {
  const last = TRANSFERS.filter((t) => t.from === key || t.to === key).map((t) => t.at).sort().at(-1) || a.openedAt;
  backdateAccount(numbers[key], a.openedAt, last);
}

console.log('balances');
let mismatch = false;
for (const [key, a] of Object.entries(ACCOUNTS)) {
  const balance = await api(a.user, 'GET', `/api/v1/accounts/${numbers[key]}/balance`);
  const expected = (expectedBalances[key] / 100).toFixed(2);
  const ok = cents(balance) === expectedBalances[key];
  mismatch ||= !ok;
  console.log(`  ${a.name.padEnd(11)} ${a.type.padEnd(8)} ${String(balance).padStart(9)}${ok ? '' : `  (expected ${expected})`}`);
}
if (mismatch) fail('a balance is not what the plan expects');
console.log('demo data ready: sign in as alice@example.com or bob.martin@example.com');
