// Helpers shared by the scripts in this folder: talk to the MySQL and Redis containers started by
// docker compose, and read .env. Nothing here prints a secret.
import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

export const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..', '..');

/** reads .env (NAME=value lines) without printing anything; values in process.env win */
export function readEnv() {
  const file = join(ROOT, '.env');
  const values = {};
  if (existsSync(file)) {
    for (const line of readFileSync(file, 'utf8').split(/\r?\n/)) {
      const match = line.match(/^\s*([A-Za-z_][A-Za-z0-9_]*)=(.*)$/);
      if (match) values[match[1]] = match[2].trim();
    }
  }
  return { ...values, ...process.env };
}

/** a value that must be set, in .env or in the environment */
export function required(env, name) {
  if (!env[name]) {
    fail(`${name} is not set: add it to .env (see .env.example)`);
  }
  return env[name];
}

export function fail(message) {
  console.error(`error: ${message}`);
  process.exit(1);
}

function docker(args, input, options = {}) {
  const result = spawnSync('docker', args, { input, encoding: 'utf8', maxBuffer: 1 << 28, ...options });
  if (result.error) {
    fail(`cannot run docker (${result.error.message}): is Docker running?`);
  }
  if (result.status !== 0) {
    fail(`docker ${args.slice(0, 3).join(' ')} failed: ${(result.stderr || '').trim()}`);
  }
  return result.stdout;
}

/**
 * runs SQL in the mysql container as root. The password is read inside the container from
 * MYSQL_ROOT_PASSWORD, so it never appears on a command line or in the output.
 * Returns the rows of the last result as arrays of strings (NULL becomes null).
 */
export function sql(statements) {
  const out = docker(['exec', '-i', 'mysql', 'sh', '-c',
    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --batch --skip-column-names --default-character-set=utf8mb4'],
  statements);
  return out.split('\n').filter((line) => line.length > 0)
    .map((line) => line.split('\t').map((cell) => (cell === 'NULL' ? null : cell)));
}

/** runs mysqldump in the mysql container and returns the dump */
export function mysqldump(databases) {
  return docker(['exec', 'mysql', 'sh', '-c',
    `MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction --routines --databases ${databases.join(' ')}`],
  undefined);
}

/** runs a redis-cli command in the redis container */
export function redis(...args) {
  return docker(['exec', 'redis', 'redis-cli', ...args], undefined).trim();
}

/** quotes a value for SQL (single quotes doubled, backslashes escaped) */
export function q(value) {
  if (value === null || value === undefined) return 'NULL';
  return `'${String(value).replace(/\\/g, '\\\\').replace(/'/g, "''")}'`;
}

export function hasFlag(name) {
  return process.argv.slice(2).includes(name);
}
