// Removes the data that tests left in the local databases: the accounts created by the smoke test,
// the k6 load test and end-to-end checks, their transfers and their audit events.
// Keycloak (users, passwords) and the Docker volumes are not touched.
//
//   node scripts/cleanup-test-data.mjs          shows what would be deleted
//   node scripts/cleanup-test-data.mjs --yes    backs up the databases, then deletes it
import { backupDatabases } from './backup-databases.mjs';
import { hasFlag, redis, sql } from './lib/stack.mjs';

// how test accounts are recognised: names and emails used by the test scripts
const TEST_ACCOUNTS = `
  account_holder_name LIKE 'Load Test %'
  OR account_holder_name LIKE 'Smoke %'
  OR email LIKE 'loadtest-%@example.com'
  OR email LIKE 'smoke%@example.com'
  OR email LIKE 'alice.e2e.%@example.com'`;

// test accounts and the transfers that touch them, in two temporary tables
// (a temporary table cannot be read twice in one MySQL statement, hence the two INSERTs)
const SELECT_TEST_DATA = `
  USE account_db;
  CREATE TEMPORARY TABLE test_accounts (account_number VARCHAR(255) PRIMARY KEY);
  INSERT INTO test_accounts SELECT account_number FROM account_db.accounts WHERE ${TEST_ACCOUNTS};
  CREATE TEMPORARY TABLE test_transactions (id VARCHAR(255) PRIMARY KEY);
  INSERT IGNORE INTO test_transactions SELECT t.id FROM transaction_db.transactions t
    JOIN test_accounts a ON a.account_number = t.sender_account_number;
  INSERT IGNORE INTO test_transactions SELECT t.id FROM transaction_db.transactions t
    JOIN test_accounts a ON a.account_number = t.receiver_account_number;
  CREATE TEMPORARY TABLE test_resources (id VARCHAR(255) PRIMARY KEY);
  INSERT IGNORE INTO test_resources SELECT account_number FROM test_accounts;
  INSERT IGNORE INTO test_resources SELECT id FROM test_transactions;`;

const COUNTS = `
  SELECT 'accounts', COUNT(*) FROM test_accounts
  UNION ALL SELECT 'transactions', COUNT(*) FROM test_transactions
  UNION ALL SELECT 'audit events', COUNT(*) FROM audit_db.audit_events e JOIN test_resources r ON r.id = e.resource_id;`;

function show(rows) {
  for (const [what, count] of rows) console.log(`  ${what.padEnd(13)} ${count}`);
}

const found = sql(SELECT_TEST_DATA + COUNTS);
const accountNumbers = sql(`${SELECT_TEST_DATA} SELECT account_number FROM test_accounts;`).map((row) => row[0]);

if (found.every(([, count]) => count === '0')) {
  console.log('no test data found: nothing to do');
  process.exit(0);
}
console.log('test data found:');
show(found);

if (!hasFlag('--yes')) {
  console.log('\nnothing deleted. Run again with --yes to back up the databases and delete it.');
  process.exit(0);
}

backupDatabases();
sql(`${SELECT_TEST_DATA}
  START TRANSACTION;
  DELETE e FROM audit_db.audit_events e JOIN test_resources r ON r.id = e.resource_id;
  DELETE t FROM transaction_db.transactions t JOIN test_transactions x ON x.id = t.id;
  DELETE a FROM account_db.accounts a JOIN test_accounts x ON x.account_number = a.account_number;
  COMMIT;`);

// fraud-check counters and averages kept in Redis for those accounts
let redisKeys = 0;
for (const accountNumber of accountNumbers) {
  redisKeys += Number(redis('DEL', `fraud:velocity${accountNumber}`, `fraud:avg_amount${accountNumber}`)) || 0;
}

console.log('deleted. Left over (should all be 0):');
show(sql(SELECT_TEST_DATA + COUNTS));
console.log(`  redis keys removed: ${redisKeys}`);
