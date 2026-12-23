// Adds to a running Keycloak the users of keycloak/banking-realm.json that it does not have yet.
//
// Keycloak imports the realm file only at its first start: a user added to the file later (such as
// loadtest@banking.local) is missing from an existing installation. This script creates the missing
// ones through the Keycloak admin API, with their password from .env and their realm roles, and
// leaves every existing user (and password) as it is. No need for docker compose down -v.
//
//   node scripts/keycloak-add-users.mjs
//
// Uses KEYCLOAK_ADMIN_USERNAME / KEYCLOAK_ADMIN_PASSWORD from .env; KEYCLOAK_URL (default http://localhost:8180).
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

import { ROOT, fail, readEnv, required } from './lib/stack.mjs';

const env = readEnv();
const KEYCLOAK = (env.KEYCLOAK_URL || 'http://localhost:8180').replace(/\/$/, '');
const REALM = 'banking';

async function call(method, path, token, body) {
  const response = await fetch(`${KEYCLOAK}${path}`, {
    method,
    headers: { Authorization: `Bearer ${token}`, ...(body ? { 'Content-Type': 'application/json' } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  if (!response.ok) {
    fail(`${method} ${path} answered ${response.status}: ${await response.text()}`);
  }
  const text = await response.text();
  return text ? JSON.parse(text) : null;
}

async function adminToken() {
  let response;
  try {
    response = await fetch(`${KEYCLOAK}/realms/master/protocol/openid-connect/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        grant_type: 'password',
        client_id: 'admin-cli',
        username: env.KEYCLOAK_ADMIN_USERNAME || 'admin',
        password: required(env, 'KEYCLOAK_ADMIN_PASSWORD'),
      }),
    });
  } catch (error) {
    fail(`cannot reach Keycloak at ${KEYCLOAK} (${error.cause?.code || error.message}): is it running?`);
  }
  if (!response.ok) {
    fail(`Keycloak admin login failed (${response.status}): check KEYCLOAK_ADMIN_USERNAME / KEYCLOAK_ADMIN_PASSWORD`);
  }
  return (await response.json()).access_token;
}

// "${NAME}" -> value of NAME in .env
function resolve(value) {
  const match = /^\$\{([A-Za-z0-9_]+)\}$/.exec(value || '');
  return match ? required(env, match[1]) : value;
}

const realm = JSON.parse(readFileSync(join(ROOT, 'keycloak', 'banking-realm.json'), 'utf8'));
// people only: service-account users belong to their client and are created with it
const people = realm.users.filter((user) => !user.serviceAccountClientId);

const token = await adminToken();
let created = 0;
for (const user of people) {
  const existing = await call('GET',
    `/admin/realms/${REALM}/users?exact=true&username=${encodeURIComponent(user.username)}`, token);
  if (existing.length > 0) {
    console.log(`  ${user.username.padEnd(28)} already there, unchanged`);
    continue;
  }
  const { realmRoles = [], credentials = [], ...fields } = user;
  await call('POST', `/admin/realms/${REALM}/users`, token, {
    ...fields,
    credentials: credentials.map((credential) => ({ ...credential, value: resolve(credential.value) })),
  });
  const [{ id }] = await call('GET',
    `/admin/realms/${REALM}/users?exact=true&username=${encodeURIComponent(user.username)}`, token);
  if (realmRoles.length > 0) {
    const roles = [];
    for (const name of realmRoles) {
      roles.push(await call('GET', `/admin/realms/${REALM}/roles/${encodeURIComponent(name)}`, token));
    }
    await call('POST', `/admin/realms/${REALM}/users/${id}/role-mappings/realm`, token, roles);
  }
  created += 1;
  console.log(`  ${user.username.padEnd(28)} created, roles: ${realmRoles.join(', ') || '(default)'}`);
}
console.log(created ? `${created} user(s) added` : 'every user of the realm file is already in Keycloak');
