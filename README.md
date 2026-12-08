<div align="center">

# Banking System with Real-Time Fraud Detection

**Event-driven Java microservices · Saga orchestration · OTP verification · Redis-backed fraud rules**

![Java](https://img.shields.io/badge/Java-17-ED8B00?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.0.0-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![Spring Cloud](https://img.shields.io/badge/Spring_Cloud-2025.1.4-6DB33F?style=flat-square&logo=spring&logoColor=white)
![Kafka](https://img.shields.io/badge/Kafka-7.4.0-231F20?style=flat-square&logo=apachekafka&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-latest-DC382D?style=flat-square&logo=redis&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8.0-4479A1?style=flat-square&logo=mysql&logoColor=white)
![Docker](https://img.shields.io/badge/Docker_Compose-3.8-2496ED?style=flat-square&logo=docker&logoColor=white)

</div>

## Overview

A banking backend built from Spring Boot microservices. Customers open accounts and transfer money, and every transfer is screened for fraud in real time.

A suspicious transfer isn't rejected. The money is held and the customer receives a one-time password (OTP):

| Customer action | Outcome |
|---|---|
| Enters the correct OTP | Transfer completes, receiver is credited |
| Doesn't respond within 5 minutes | Transfer cancelled, sender refunded automatically |
| Enters a wrong OTP | Account blocked, sender refunded |

Each service owns its own data, so the services stay consistent through an **orchestrated Saga**. The Transaction Service drives every step, and a refund undoes the debit if a later step fails.

## Key numbers

| | Value |
|---|---|
| Fraud velocity limit | **5 transactions / 60 s** per account (max 300/hour) |
| Amount spike rule | amount **> 5×** the account's running average |
| Balance drain rule | amount **> 90%** of the current balance |
| OTP | **6 digits**, valid **5 minutes** (Redis TTL) |
| Gateway rate limit | token bucket per client IP: **10 req/s**, burst **20** (600 req/min) |
| Daily transfer limit | **100,000** (SAVINGS) · **500,000** (CURRENT / FIXED_DEPOSIT) |
| Account number | **12 digits**, generated with `SecureRandom` |
| Money precision | `DECIMAL(15,2)` |
| Scale | **6** services · **7** Kafka topics · **4** Saga steps |

## Architecture

![System architecture](docs/images/architecture.png)

| Service | Port | Responsibility |
|---|---|---|
| **api-gateway** | 8080 | Single entry point, routing, IP-based rate limiting (Redis) |
| **account-service** | 8081 | Accounts, balances, debit / credit / block (MySQL) |
| **transaction-service** | 8082 | Transfers, **Saga orchestrator**, OTP, refunds (MySQL + Redis) |
| **fraud-detection-service** | 8083 | 3-rule fraud engine on every transfer (Redis) |
| **payment-service** | 8084 | Payments (in progress) |
| **notification-service** | 8085 | OTP and alert notifications |

Services call each other synchronously with **OpenFeign** (debit, credit, balance) and asynchronously through **Kafka** (everything else).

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
| API Gateway | client IP | 10 req/s, burst 20 | `429 Too Many Requests` |
| Fraud engine | account number | 5 tx / 60 s | OTP verification |

## User flow

![User flow](docs/images/user-flow.png)

## Class diagram

![Class diagram](docs/images/class-diagram.png)

## Kafka events

![Kafka topics](docs/images/kafka-topics.png)

Messages are keyed by `transactionId`, which keeps all events for one transaction in order on the same partition.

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

## API

| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/api/v1/accounts` | Create an account |
| `GET` | `/api/v1/accounts/{accountNumber}` | Account details |
| `GET` | `/api/v1/accounts/{accountNumber}/balance` | Balance |
| `PUT` | `/api/v1/accounts/{accountNumber}/block` | Block an account |
| `POST` | `/api/v1/transactions/transfer` | Start a transfer |
| `POST` | `/api/v1/transactions/{transactionId}/verify?otp=` | Verify an OTP |
| `GET` | `/api/v1/transactions/{transactionId}` | Transaction details |
| `GET` | `/api/v1/transactions/account/{accountNumber}` | Transaction history |

## Getting started

**Prerequisites:** JDK 17+, Docker with Docker Compose, Git. Maven is optional, because each service includes a Maven Wrapper.

```bash
# 1. Clone
git clone https://github.com/Zineb06/Banking-System-With-Fraud-Detection-Java-Microservices.git
cd Banking-System-With-Fraud-Detection-Java-Microservices

# 2. Start Kafka, ZooKeeper, MySQL (root/root) and Redis
docker compose up -d

# 3. Run each service in its own terminal (account-service first)
cd account-service && ./mvnw spring-boot:run          # Windows: mvnw.cmd spring-boot:run
cd transaction-service && ./mvnw spring-boot:run
cd fraud-detection-service && ./mvnw spring-boot:run -Dspring-boot.run.arguments=--server.port=8083
cd notification-service && ./mvnw spring-boot:run
cd api-gateway && ./mvnw spring-boot:run

# 4. Check that a service is up
curl http://localhost:8081/actuator/health
```

The `account_db` database and its tables are created automatically on first start.

**Try a transfer**

```bash
curl -X POST localhost:8081/api/v1/accounts -H "Content-Type: application/json" \
  -d '{"accountHolderName":"Alice","email":"alice@example.com","phone":"0600000001","accountType":"SAVINGS","initialDeposit":1000}'

curl -X POST localhost:8082/api/v1/transactions/transfer -H "Content-Type: application/json" \
  -d '{"senderAccountNumber":"<ALICE>","receiverAccountNumber":"<BOB>","amount":900}'   # > 90% of balance → OTP
```

Stop everything with `docker compose down`.

## Roadmap

- [ ] Gateway routes and `RequestRateLimiter` configuration (the IP `KeyResolver` bean already exists)
- [ ] Wire the `fraud.check.clean` and `fraud.detected` listeners, and align the `transaction.completed` topic name
- [ ] Missing REST mappings: `credit`, `verify`, and `POST` for `transfer`
- [ ] Notification Service delivery (email/SMS) and Payment Service logic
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
