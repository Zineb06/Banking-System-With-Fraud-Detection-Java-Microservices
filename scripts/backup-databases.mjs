// Backs up the four application databases into backups/ (git-ignored).
//
//   node scripts/backup-databases.mjs
//
// Restore:   docker exec -i mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot' < backups/<file>.sql
import { mkdirSync, writeFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { pathToFileURL } from 'node:url';

import { ROOT, mysqldump } from './lib/stack.mjs';

export const DATABASES = ['account_db', 'transaction_db', 'payment_db', 'audit_db'];

export function backupDatabases() {
  const dir = join(ROOT, 'backups');
  mkdirSync(dir, { recursive: true });
  const stamp = new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19);
  const file = join(dir, `banking-${stamp}.sql`);
  writeFileSync(file, mysqldump(DATABASES));
  console.log(`backup written: ${relative(ROOT, file)}`);
  return file;
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  backupDatabases();
}
