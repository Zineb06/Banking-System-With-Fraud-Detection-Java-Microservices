<div align="center">

# Banking System with Real-Time Fraud Detection

**Event-driven Java microservices · Saga orchestration · OTP verification · Redis-backed fraud rules · Keycloak (OAuth2 / JWT)**

![Java](https://img.shields.io/badge/Java-17-ED8B00?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.0.0-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![Spring Cloud](https://img.shields.io/badge/Spring_Cloud-2025.1.4-6DB33F?style=flat-square&logo=spring&logoColor=white)
![Kafka](https://img.shields.io/badge/Kafka-7.4.0-231F20?style=flat-square&logo=apachekafka&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-latest-DC382D?style=flat-square&logo=redis&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8.0-4479A1?style=flat-square&logo=mysql&logoColor=white)
![Keycloak](https://img.shields.io/badge/Keycloak-26.8-4D4D4D?style=flat-square&logo=keycloak&logoColor=white)
![Docker](https://img.shields.io/badge/Docker_Compose-3.8-2496ED?style=flat-square&logo=docker&logoColor=white)

</div>

## Overview

A banking backend built from Spring Boot microservices. Customers open accounts and transfer money, and every transfer is screened for fraud in real time.

A suspicious transfer isn't rejected. The money is held and the customer receives a one-time password (OTP) by email:

| Customer action | Outcome |
|---|---|
| Enters the correct OTP | Transfer completes, receiver is credited |
| Enters the OTP after it expired (5 minutes) | Transfer cancelled, sender refunded |
| Enters a wrong OTP | Transfer stays pending, 2 attempts left |
| Enters a wrong OTP 3 times | Account blocked, sender refunded |

Customers log in through **Keycloak**. Every request carries a JWT, and each customer can only see and use their own accounts. Every sensitive action is written to an append-only **audit log**.

Each service owns its own data, so the services stay consistent through an **orchestrated Saga**. The Transaction Service drives every step, and a refund undoes the debit if a later step fails.

## Key numbers

| | Value |
|---|---|
| Fraud velocity limit | **5 transactions / 60 s** per account (max 300/hour) |
| Amount spike rule | amount **> 5×** the account's running average |
| Balance drain rule | amount **> 90%** of the current balance |
| OTP | **6 digits** (`SecureRandom`), valid **5 minutes** (Redis TTL), **3 attempts** |
| Access token | JWT valid **5 minutes**; session ends after **30 min** idle; refresh tokens single-use |
| Login brute force | **5** wrong passwords lock the user (1 min, growing up to 15 min) |
| Gateway rate limit | token bucket per logged-in user (per IP without login): **10 req/s**, burst **20** |
| Daily transfer limit | **100,000** (SAVINGS) · **500,000** (CURRENT / FIXED_DEPOSIT) |
| Account number | **12 digits**, generated with `SecureRandom` |
| Money precision | `DECIMAL(15,2)` |
| Scale | **7** services · **8** Kafka topics · **4** Saga steps |

## Architecture

![System architecture](docs/images/architecture.png)

| Service | Port | Responsibility |
|---|---|---|
| **api-gateway** | 8080 (8443 HTTPS) | Single entry point, JWT check, routing, per-user rate limiting (Redis) |
| **account-service** | 8081 | Accounts and their owners, balances, debit / credit / block (MySQL) |
| **transaction-service** | 8082 | Transfers, **Saga orchestrator**, OTP, refunds (MySQL + Redis) |
| **fraud-detection-service** | 8083 | 3-rule fraud engine on every transfer (Redis) |
| **payment-service** | 8084 | Razorpay orders and signed webhooks (MySQL) |
| **notification-service** | 8085 | Emails the OTP to the account holder |
| **audit-service** | 8086 | Stores the audit trail, searchable by admins (MySQL) |
| Keycloak | 8180 | Login, users, roles, tokens |
| Mailpit | 8025 | Local inbox that catches every email (development) |

Services call each other synchronously with **OpenFeign** / `RestClient` (debit, credit, account lookups) and asynchronously through **Kafka** (everything else).

## The Saga: how a transfer works

![Saga sequence diagram](docs/images/saga-sequence.png)

| Step | What happens | If it fails |
|:---:|---|---|
| **1. Reserve** | Sender debited via Feign, transaction saved as `PROCESSING` | n/a |
| **2. Fraud check** | `transaction.initiated` → Fraud Detection → `fraud.check.clean` or `verification.required` | Suspicious → OTP sent, status `PENDING_VERIFICATION` |
| **3. Complete** | Status `COMPLETED`, `transaction.completed` → receiver credited | n/a |
| **4. Compensate** | OTP expired → refund · wrong OTP → `fraud.detected` (block account) + refund | Status `FLAGGED`, `transaction.refunded` |

The sender is debited first, so the same money can't be spent twice while the asynchronous fraud check runs.

![Transaction state machine](docs/images/transaction-states.png)

## Fraud detection

![Fraud detection rules](docs/images/fraud-rules.png)

The thresholds are set in `fraud-detection-service/src/main/resources/application.yaml`:

```yaml
fraud:
  max-transactions-per-minute: 5
  suspicious-amount-multiplier: 5
  max-balance-percentage: 0.90
```

Traffic is limited at two levels:

| Level | Key | Limit | When exceeded |
|---|---|---|---|
| API Gateway | user id (IP without login) | 10 req/s, burst 20 | `429 Too Many Requests` |
| Fraud engine | account number | 5 tx / 60 s | OTP verification |

## User flow

![User flow](docs/images/user-flow.png)

## Class diagram

![Class diagram](docs/images/class-diagram.png)

## Kafka events

![Kafka topics](docs/images/kafka-topics.png)

Messages are keyed by `transactionId`, which keeps all events for one transaction in order on the same partition.

An 8th topic, `audit.events`, carries the audit trail from every service to the audit-service (see [Security](#security)).

## Security

### How a request is checked

```
User ──login──▶ Keycloak ──▶ JWT (user id, roles, expires in 5 min)
User ──request + "Authorization: Bearer <JWT>"──▶ API Gateway ──▶ service
```

1. **Gateway**: rejects any request without a valid Keycloak JWT (`401`), except the Razorpay webhook, which is checked by its HMAC signature instead. It never forwards `deduct` or `credit` (`403`), even with a valid token.
2. **Each service** checks the JWT again (signature, expiry, issuer, audience `banking-api`), then the role, then **ownership**: an account belongs to the Keycloak user who created it, and a transfer can only come from one of your own accounts.

| Role | Who | Can |
|---|---|---|
| `CUSTOMER` | every user who signs up | open accounts, see **their own** accounts and transactions, transfer and pay **from their own** accounts, confirm their OTP |
| `ADMIN` | bank staff | read any account or transaction, block accounts, read the audit log. Cannot move money |
| `SERVICE` | the services themselves | `deduct` / `credit` / read any account. Only between services |

A wrong role gives `403`, someone else's account gives `403` (and an audit entry).

### Service-to-service calls

transaction-service, fraud-detection-service and payment-service each have their own Keycloak client. They get a token with the **client credentials** grant (role `SERVICE`) and send it on every call to account-service. The token is cached and renewed shortly before it expires.

### Secrets

All secrets (database, Keycloak, Razorpay, email) live in a `.env` file at the project root, which is in `.gitignore`. [`.env.example`](.env.example) lists them with empty values. Docker Compose reads `.env`, and so does every service started with `mvnw`. The CI fails if a `.env` or key file is ever committed.

### Audit log

Every service sends events to the `audit.events` topic: **who** (Keycloak user id, or `system:...`), **what** (`TRANSFER_INITIATED`, `OTP_VERIFICATION`, `ACCOUNT_BLOCKED`, `PAYMENT_COMPLETED`...), **when**, **from which IP**, and the **result** (`SUCCESS`, `FAILURE`, `DENIED`). The audit-service stores them in `audit_db`:

- append-only: the entity is `@Immutable` and the repository has no update or delete method
- each event has an id, so a message delivered twice is stored once
- admins search it: `GET /api/v1/audit/events?actor=<user id>&outcome=DENIED`
- OTPs, passwords and tokens are never written to it (nor to the logs)

Keycloak records logins, failed logins and registrations itself (admin console → *Events*, kept 90 days).

### OTP

6 digits from `SecureRandom`, stored in Redis for 5 minutes, compared in constant time, emailed to the account holder by the notification-service. Only the customer who started the transfer can confirm it; after 3 wrong attempts the transfer is refunded and the account blocked.

## Tech stack

| Technology | Version |
|---|---|
| Java | 17 |
| Spring Boot | 4.0.0 |
| Spring Cloud (Gateway WebFlux, OpenFeign) | 2025.1.4 |
| Spring Data JPA, Spring Kafka, Spring Data Redis, Validation, Actuator, Mail | managed by Spring Boot 4.0.0 |
| Apache Kafka / ZooKeeper (Confluent) | 7.4.0 |
| MySQL | 8.0 |
| Redis | latest |
| Maven (wrapper included) | 3.10.0 |
| Lombok | managed by Spring Boot |
| Spring Security (OAuth2 resource server and client) | managed by Spring Boot 4.0.0 |
| Keycloak | 26.8 |
| Mailpit (local email) | 1.35 |
| k6 (load test) | 1.8.3 |

## Getting started

**Prerequisites:** JDK 17+, Docker with Docker Compose, Git. Maven is optional, because each service includes a Maven Wrapper.

```bash
# 1. Clone
git clone https://github.com/Zineb06/Banking-System-With-Fraud-Detection-Java-Microservices.git
cd Banking-System-With-Fraud-Detection-Java-Microservices

# 2. Create your .env and fill in every empty value (openssl rand -hex 32 makes good secrets)
cp .env.example .env

# 3. Start Kafka, ZooKeeper, MySQL, Redis, Keycloak and Mailpit
docker compose up -d

# 4. Run each service in its own terminal (account-service first)
cd account-service && ./mvnw spring-boot:run          # Windows: mvnw.cmd spring-boot:run
cd transaction-service && ./mvnw spring-boot:run
cd fraud-detection-service && ./mvnw spring-boot:run
cd notification-service && ./mvnw spring-boot:run
cd payment-service && ./mvnw spring-boot:run
cd audit-service && ./mvnw spring-boot:run
cd api-gateway && ./mvnw spring-boot:run

# 4 (instead). Or run everything in Docker: package the jars, then start the "app" profile
#   for s in */pom.xml; do (cd "$(dirname "$s")" && ./mvnw -q -DskipTests package); done
#   docker compose --profile app up -d --build

# 5. Check that the gateway is up
curl http://localhost:8080/actuator/health
```

Databases and tables are created automatically on first start. Keycloak imports the `banking` realm (roles, clients, token lifetimes, demo users) from [`keycloak/banking-realm.json`](keycloak/banking-realm.json) on its first start. After changing that file, run `docker compose down -v` (this deletes all local data).

| Page | URL |
|---|---|
| Keycloak admin console | http://localhost:8180 (`KEYCLOAK_ADMIN_USERNAME` / `KEYCLOAK_ADMIN_PASSWORD`) |
| Mailpit, the OTP emails | http://localhost:8025 |

**Try a transfer**

The demo customer `alice@example.com` (password `DEMO_CUSTOMER_PASSWORD` from `.env`) is created with Keycloak. Everything goes through the gateway with her token:

```bash
# log in (password grant: enabled on the banking-app client for development only)
TOKEN=$(curl -s localhost:8180/realms/banking/protocol/openid-connect/token \
  -d grant_type=password -d client_id=banking-app \
  -d username=alice@example.com -d password="<DEMO_CUSTOMER_PASSWORD>" | jq -r .access_token)

# open two accounts (Alice owns both)
curl -X POST localhost:8080/api/v1/accounts -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"accountHolderName":"Alice","email":"alice@example.com","phone":"0600000001","accountType":"SAVINGS","initialDeposit":1000}'
curl -X POST localhost:8080/api/v1/accounts -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"accountHolderName":"Alice savings","email":"alice.savings@example.com","phone":"0600000001","accountType":"SAVINGS","initialDeposit":10}'
curl localhost:8080/api/v1/accounts/mine -H "Authorization: Bearer $TOKEN"

# > 90% of the balance → OTP, emailed to the account (open Mailpit)
curl -X POST localhost:8080/api/v1/transactions/transfer -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"senderAccountNumber":"<FIRST>","receiverAccountNumber":"<SECOND>","amount":950}'
curl -X POST "localhost:8080/api/v1/transactions/<TRANSACTION_ID>/verify?otp=<OTP>" -H "Authorization: Bearer $TOKEN"
```

The token expires after 5 minutes: log in again to get a new one. Stop everything with `docker compose down`.

### Web frontend

The Angular frontend lives in its own repository:
[Banking-system-front-Angular](https://github.com/Zineb06/Banking-system-front-Angular).

```bash
# with the backend running (steps 1 to 5 above)
git clone https://github.com/Zineb06/Banking-system-front-Angular.git
cd Banking-system-front-Angular
npm install
npm start                  # http://localhost:3000, signs in with Keycloak, calls the gateway on :8080
```

Sign in as `alice@example.com` or `admin@banking.local` with the passwords from your `.env`.

- **Sign-in**: the `banking-app` Keycloak client accepts `http://localhost:3000/*` as a redirect URI (PKCE S256).
- **API calls**: the gateway answers browsers only from the origins in `CORS_ALLOWED_ORIGINS`
  (default `http://localhost:3000,http://localhost:5173`). CORS is handled by the gateway alone;
  the services behind it have none.
- **Deploying the frontend elsewhere** (e.g. Vercel): add its URL to `CORS_ALLOWED_ORIGINS`, and to the
  redirect URIs and web origins of the `banking-app` client in the Keycloak admin console. The backend
  itself must then be reachable over HTTPS from the internet.

### HTTPS

The gateway, the only entry point, can serve HTTPS on port 8443 (HSTS header included):

```bash
# once: a certificate your computer trusts, with mkcert (https://github.com/FiloSottile/mkcert)
mkcert -install
mkdir certs && mkcert -cert-file certs/localhost.pem -key-file certs/localhost-key.pem localhost 127.0.0.1

# gateway with mvnw
cd api-gateway && SPRING_PROFILES_ACTIVE=https ./mvnw spring-boot:run     # https://localhost:8443
# gateway in Docker: put GATEWAY_PROFILES=https in .env, then docker compose --profile app up -d
```

`certs/` is in `.gitignore`. Inside Docker's private network the services still talk plain HTTP. Online, put the gateway behind a proxy or load balancer with a real certificate (for example Caddy with Let's Encrypt), run Keycloak in production mode with HTTPS, and turn off the password grant of `banking-app`.

### Load test

[`load-test/transfer-load-test.js`](load-test/transfer-load-test.js) is a [k6](https://grafana.com/docs/k6/latest/set-up/install-k6/) test. It creates 50 accounts, then sends transfers at a rising rate (50 → 100 → 200 → 400 per second, 5 minutes in total). The run passes only with under 1% errors and 95% of transfers answered within 500 ms.

The test signs in as `loadtest@banking.local`, a user kept for tests, so its accounts and transfers never appear in a demo user's dashboard.

1. Raise the limits meant for real users: uncomment the "Load test only" lines of `.env`, then restart the services. Comment them out again afterwards.
2. Run it, ideally on a quiet machine, with everything in Docker:
   ```bash
   k6 run -e K6_PASSWORD=<LOADTEST_PASSWORD> load-test/transfer-load-test.js
   # higher target: -e MAX_RATE=800
   ```
3. Read the results: `http_reqs` / `transfers_accepted` give the accepted transfers per second, and `http_req_duration{name:transfer}` the latency (p95, p99).
4. Transfers finish asynchronously (Kafka, fraud check), so also measure the **completed** rate in MySQL, using the start time printed at the end of the run:
   ```sql
   SELECT COUNT(*) / TIMESTAMPDIFF(SECOND, MIN(created_at), MAX(completed_at)) AS completed_per_second
   FROM transaction_db.transactions
   WHERE status = 'COMPLETED' AND created_at >= '<start time>';
   ```

Write down the machine (CPU, RAM) with the numbers: they only mean something together.

### Local data

**Users added to the realm file later.** Keycloak imports [`keycloak/banking-realm.json`](keycloak/banking-realm.json) only at its first start. To add the users your installation does not have yet (for example `loadtest@banking.local`), without `docker compose down -v` and without touching existing users or passwords:

```bash
node scripts/keycloak-add-users.mjs    # uses KEYCLOAK_ADMIN_PASSWORD and the users' passwords from .env
```

Scripts in [`scripts/`](scripts) work on the databases of the running Docker stack (they need Node.js 18+ and Docker). They read the MySQL password inside the container and never print a secret.

```bash
# back up account_db, transaction_db, payment_db and audit_db into backups/ (git-ignored)
node scripts/backup-databases.mjs

# remove what tests left behind (smoke-test, load-test and end-to-end accounts, their transfers and audit events)
node scripts/cleanup-test-data.mjs          # shows what would be deleted
node scripts/cleanup-test-data.mjs --yes    # backs up first, then deletes
```

Restore a backup: `docker exec -i mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot' < backups/<file>.sql`

**Demo data.** A realistic dataset for the frontend or a demo: three months of everyday banking between two flatmates.

```bash
node scripts/keycloak-add-users.mjs      # once, if your Keycloak predates bob.martin@example.com
node scripts/seed-demo-data.mjs          # creates the demo data; does nothing if it is already there
node scripts/seed-demo-data.mjs --reset  # backs up, removes the demo data only, creates it again
```

| Customer | Sign in as (password in `.env`) | Accounts |
|---|---|---|
| Alice Demo | `alice@example.com` (`DEMO_CUSTOMER_PASSWORD`) | current account (about 2,700), savings account (19,400) |
| Bob Martin | `bob.martin@example.com` (`DEMO_BOB_PASSWORD`) | current account (about 5,150) |

It sends 20 everyday transfers from late September to December (rent share, groceries, utilities, a monthly move to savings, a birthday and a Christmas present, refunds from Bob) and one large transfer from the savings account that the fraud check flagged: the OTP was never entered, so it expired and the money was refunded (status `FLAGGED`). The admin (`admin@banking.local`) sees the whole story in the audit log.

Everything goes through the gateway with real Keycloak tokens, so balances, Kafka events, the fraud saga and the audit trail are consistent; afterwards the dates are moved back with SQL. The transfers are paced and ordered to stay below the fraud rules (velocity, amount compared with the running average, share of the balance), and the script checks its plan against those rules before sending anything. It takes about five minutes.

## Roadmap

- [x] Gateway routes and `RequestRateLimiter` configuration
- [x] Wire the `fraud.check.clean` and `fraud.detected` listeners, and align the `transaction.completed` topic name
- [x] Missing REST mappings: `credit`, `verify`, and `POST` for `transfer`
- [x] Login and roles with Keycloak (JWT), ownership checks, service-to-service tokens
- [x] OTP delivery by email, 3 attempts, audit log, HTTPS at the gateway, secrets in `.env`
- [x] Crediting the account when a Razorpay payment completes (once per payment, even if the webhook is repeated)
- [ ] SMS delivery
- [ ] Refund expired OTP transfers automatically (today the refund happens when the customer tries to verify)
- [ ] Enforce the daily transaction limit
- [ ] Tests with Testcontainers, OpenAPI documentation, Dockerfiles for every service

## Contributing

1. Fork the repository
2. Create a branch: `git checkout -b feat/my-feature`
3. Commit with [Conventional Commits](https://www.conventionalcommits.org/) (`feat:`, `fix:`, `docs:`)
4. Open a Pull Request against `main`

The diagrams are [Mermaid](https://mermaid.js.org/) sources in [`docs/diagrams/`](docs/diagrams/). After editing one, re-render it:

```bash
npx -p @mermaid-js/mermaid-cli mmdc -i docs/diagrams/saga-sequence.mmd -o docs/images/saga-sequence.png -s 2 -b white
```

---

<div align="center">

Built by [Zineb06](https://github.com/Zineb06)

</div>
