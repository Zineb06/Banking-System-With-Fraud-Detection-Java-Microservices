<div align="center">

# Banking System with Real-Time Fraud Detection

### Event-driven Java microservices · Saga orchestration · OTP step-up verification · Redis-backed fraud rules

![Java](https://img.shields.io/badge/Java-17-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.0.0-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)
![Spring Cloud](https://img.shields.io/badge/Spring_Cloud-2025.1.4-6DB33F?style=for-the-badge&logo=spring&logoColor=white)
![Apache Kafka](https://img.shields.io/badge/Kafka-Confluent_7.4.0-231F20?style=for-the-badge&logo=apachekafka&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-latest-DC382D?style=for-the-badge&logo=redis&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8.0-4479A1?style=for-the-badge&logo=mysql&logoColor=white)
![Docker](https://img.shields.io/badge/Docker_Compose-3.8-2496ED?style=for-the-badge&logo=docker&logoColor=white)
![Maven](https://img.shields.io/badge/Maven-3.10.0-C71A36?style=for-the-badge&logo=apachemaven&logoColor=white)

</div>

---

## Table of Contents

1. [What is this project?](#what-is-this-project)
2. [Key numbers at a glance](#key-numbers-at-a-glance)
3. [System architecture](#system-architecture)
4. [Microservices](#microservices)
5. [Tech stack & versions](#tech-stack--versions)
6. [The Saga: how a transfer works](#the-saga-how-a-transfer-works)
7. [Transaction lifecycle (state machine)](#transaction-lifecycle-state-machine)
8. [Fraud detection engine](#fraud-detection-engine)
9. [Rate limiting & throughput](#rate-limiting--throughput)
10. [User flow](#user-flow)
11. [Class diagram](#class-diagram)
12. [Database schema](#database-schema)
13. [Kafka event map](#kafka-event-map)
14. [Redis key design](#redis-key-design)
15. [REST API reference](#rest-api-reference)
16. [Project structure](#project-structure)
17. [Getting started (clone, install, run)](#getting-started)
18. [Configuration reference](#configuration-reference)
19. [Deploying with Docker](#deploying-with-docker)
20. [Roadmap & known issues](#roadmap--known-issues)
21. [Contributing](#contributing)

---

## What is this project?

This is a **banking backend built from Spring Boot microservices**. It lets customers **open accounts** and **transfer money**, and it screens **every transfer for fraud in real time**. The fraud check runs asynchronously, so the customer doesn't wait for it.

When a transfer looks suspicious, the system doesn't reject it outright. It **holds the money** and sends the customer a **one-time password (OTP)**. What happens next depends on the customer:

| Customer action | Outcome |
|---|---|
| Enters the **correct OTP** | The transfer completes and the receiver is credited |
| **Doesn't respond** within 5 minutes | The transfer is cancelled and the sender is **refunded automatically** |
| Enters a **wrong OTP** | The account is **blocked** and the sender is **refunded** |

Transfers span several services, and each one owns its own data. To keep them consistent, the project uses the **Saga pattern (orchestration)**: the **Transaction Service** is the orchestrator, and every step has a **compensating action** (a refund) that undoes it if a later step fails.

### Highlights

- **Microservices**: 5 business services plus an API gateway, each deployable on its own
- **Event-driven**: Apache Kafka carries the asynchronous messages between services
- **Saga with compensation**: a failed step triggers an automatic refund, so money is never lost
- **3-rule fraud engine**: velocity, amount spike, and balance drain, with state kept in Redis
- **OTP step-up authentication**: 6-digit OTP stored in Redis with a 5-minute TTL
- **Rate limiting at the edge**: Spring Cloud Gateway token bucket, keyed by client IP and backed by Redis
- **Synchronous calls where needed**: OpenFeign for balance checks and debits/credits
- **One-command infrastructure**: Kafka, ZooKeeper, Redis and MySQL via Docker Compose

---

## Key numbers at a glance

These numbers come straight from the code and configuration:

| Metric | Value | Where it is defined |
|---|---|---|
| **Max transactions per account per minute** (fraud velocity rule) | **5 tx / 60 s** (≈ 0.083 tx/s, max **300 tx/hour**) | `fraud.max-transactions-per-minute` |
| **Amount spike threshold** | **> 5×** the account's running average | `fraud.suspicious-amount-multiplier` |
| **Balance drain threshold** | **> 90 %** of the current balance | `fraud.max-balance-percentage` |
| **OTP length** | **6 digits** (100000–999999) | `TransactionEventConsumer` |
| **OTP validity** | **5 minutes** (Redis TTL) | `OTP_EXPIRATION_TIME` |
| **Velocity window** | **60 seconds** (Redis TTL) | `FraudDetectionService` |
| **Account number** | **12 digits**, cryptographically random (`SecureRandom`), unique | `AccountService` |
| **Daily limit: SAVINGS** | **100,000** | `AccountService.createAccount` |
| **Daily limit: CURRENT / FIXED_DEPOSIT** | **500,000** | `AccountService.createAccount` |
| **Money precision** | `DECIMAL(15,2)` (up to 9,999,999,999,999.99) | JPA entities |
| **Gateway rate limit** | Token bucket per client IP (recommended **10 req/s**, burst **20**, i.e. 600 req/min per IP) | `RateLimiterConfig` + gateway config |
| **Services** | **6** (gateway + 5 business services) | |
| **Kafka topics** | **7** | see [Kafka event map](#kafka-event-map) |
| **Saga steps** | **4** (debit → fraud check → complete *or* compensate) | `TransactionService` |

---

## System architecture

![System architecture](docs/images/architecture.png)

**How the pieces work together**

1. All client traffic enters through the **API Gateway**, which applies **IP-based rate limiting** (a Redis token bucket) and routes each request to the right service.
2. The **Transaction Service** coordinates the Saga. It calls the **Account Service** synchronously through **OpenFeign** to debit or credit money, and it talks to the other services asynchronously through **Kafka**.
3. The **Fraud Detection Service** reads every `transaction.initiated` event, checks the transfer against **3 rules** (state in Redis), and publishes a verdict.
4. The **Notification Service** sends OTPs and alerts to the customer.
5. **MySQL** stores accounts and transactions. **Redis** stores the short-lived data: OTPs, velocity counters, running averages and rate-limit buckets.

---

## Microservices

| Service | Port | Responsibility | Storage | Talks to |
|---|---|---|---|---|
| **api-gateway** | `8080`* | Single entry point, routing, **IP-based rate limiting** | Redis (reactive) | All services |
| **account-service** | `8081` | Create accounts, read balances, **debit / credit / block** | MySQL (`account_db`) | Kafka (consumer) |
| **transaction-service** | `8082` | Transfers, **Saga orchestrator**, OTP generation and verification, refunds | MySQL + Redis | Account (Feign), Kafka |
| **fraud-detection-service** | `8083`* | **3-rule fraud engine** on every transaction | Redis | Account (Feign), Kafka |
| **payment-service** | `8084`* | Payments module (scaffolded, in progress) | MySQL + Redis | Kafka |
| **notification-service** | `8085` | Sends OTPs, fraud alerts and refund notices (email/SMS) | none | Kafka (consumer) |

<sub>* Recommended port. No port is set in that service's `application.yaml` yet, so Spring Boot falls back to `8080`. Set `server.port` before running several services on one machine (see [Configuration](#configuration-reference)).</sub>

---

## Tech stack & versions

| Layer | Technology | Version |
|---|---|---|
| Language | **Java (OpenJDK)** | **17** (`java.version` in every `pom.xml`) |
| Framework | **Spring Boot** | **4.0.0** |
| Cloud | **Spring Cloud** (Gateway, OpenFeign) | **2025.1.4** |
| API Gateway | `spring-cloud-starter-gateway-server-webflux` | managed by Spring Cloud 2025.1.4 |
| HTTP client | `spring-cloud-starter-openfeign` | managed by Spring Cloud 2025.1.4 |
| Web | `spring-boot-starter-webmvc` | managed by Spring Boot 4.0.0 |
| Persistence | `spring-boot-starter-data-jpa` (Hibernate) + `mysql-connector-j` | managed by Spring Boot 4.0.0 |
| Messaging | `spring-boot-starter-kafka` | managed by Spring Boot 4.0.0 |
| Cache / state | `spring-boot-starter-data-redis` (`-reactive` in the gateway) | managed by Spring Boot 4.0.0 |
| Validation | `spring-boot-starter-validation` (Jakarta Bean Validation) | managed by Spring Boot 4.0.0 |
| Email | `spring-boot-starter-mail` | managed by Spring Boot 4.0.0 |
| Monitoring | `spring-boot-starter-actuator` (`/actuator/health`, `/actuator/info`) | managed by Spring Boot 4.0.0 |
| Boilerplate | **Lombok** | managed by Spring Boot 4.0.0 |
| Build | **Maven** (via Maven Wrapper `3.3.4`) | **3.10.0** |
| Message broker | **Apache Kafka**: `confluentinc/cp-kafka` | **7.4.0** (Kafka 3.4) |
| Coordination | **ZooKeeper**: `confluentinc/cp-zookeeper` | **7.4.0** |
| Database | **MySQL** | **8.0** |
| In-memory store | **Redis** | `latest` |
| Containers | **Docker Compose** file format | **3.8** |

---

## The Saga: how a transfer works

A transfer touches several services, and each owns its own database, so a single ACID transaction can't cover it. The project uses an **orchestrated Saga** instead: the **Transaction Service** drives every step and runs a **compensating transaction** (a refund) if something goes wrong.

![Saga sequence diagram](docs/images/saga-sequence.png)

### Saga steps

| Step | Name | Type | What happens | Compensation |
|:---:|---|---|---|---|
| **1** | **Reserve funds** | Sync (Feign) | `PUT /accounts/{sender}/deduct`: the sender is debited and the transaction is saved as `PROCESSING` | Refund via `PUT /accounts/{sender}/credit` |
| **2** | **Fraud check** | Async (Kafka) | `transaction.initiated` → Fraud Detection → `fraud.check.clean` **or** `verification.required` | n/a |
| **2b** | **Step-up OTP** | Async (Kafka) | 6-digit OTP saved in Redis (5 min TTL), status `PENDING_VERIFICATION`, OTP sent through `transaction.otp.generated` | n/a |
| **3** | **Complete** | Async (Kafka) | Status `COMPLETED`, then `transaction.completed` → Account Service credits the receiver | n/a |
| **4** | **Compensate** | Sync + Async | OTP expired → **refund**. Wrong OTP → **`fraud.detected` (block account) + refund**. Status `FLAGGED`, then `transaction.refunded` | *(this step is the compensation)* |

> **Why debit first?** Reserving the funds up front stops the sender from spending the same money twice while the asynchronous fraud check runs. If the check fails, Step 4 refunds the money.

---

## Transaction lifecycle (state machine)

![Transaction state machine](docs/images/transaction-states.png)

| Status | Meaning |
|---|---|
| `PENDING` | Created, not yet processed (reserved for future use) |
| `PROCESSING` | Sender debited, waiting for the fraud verdict |
| `PENDING_VERIFICATION` | Flagged as suspicious, waiting for the customer's OTP |
| `COMPLETED` | Receiver credited, transfer finished |
| `FLAGGED` | Cancelled by the Saga compensation, sender refunded |
| `FAILED` | Technical failure |

---

## Fraud detection engine

Every transaction runs through **three rules in order**. The first rule that matches marks the transfer as suspicious and triggers OTP verification.

![Fraud detection rules](docs/images/fraud-rules.png)

| # | Rule | Logic | Threshold | State (Redis) |
|:---:|---|---|---|---|
| 1 | **Velocity** | `INCR fraud:velocity{account}`. On the first hit, `EXPIRE 60s` | **more than 5 transactions per 60 s** | Counter with a 60 s TTL |
| 2 | **Amount spike** | Compares the amount with the account's running average, then updates the average: `avg = (avg + amount) / 2` | **amount > 5 × average** | `fraud:avg_amount{account}` |
| 3 | **Balance drain** | Fetches the live balance from the Account Service (Feign) | **amount > 90 % of balance** | n/a |

**Example**

```text
Account average = 200.00, balance = 1,000.00
→ transfer 950.00 : rule 2 (950 > 5 × 200 = 1000)? No · rule 3 (950 > 900)? YES → OTP required
→ 6 transfers in 40 s : the 6th trips rule 1 (6 > 5)        → OTP required
```

All thresholds are **configurable** in `fraud-detection-service/src/main/resources/application.yaml`:

```yaml
fraud:
  max-transactions-per-minute: 5
  suspicious-amount-multiplier: 5
  max-balance-percentage: 0.90
```

---

## Rate limiting & throughput

The system limits traffic at **two levels**:

### 1. Edge: API Gateway (per client IP)

The gateway defines a `KeyResolver` bean that **buckets requests by client IP address** ([RateLimiterConfig.java](api-gateway/src/main/java/com/banking/apigateway/config/RateLimiterConfig.java)):

```java
@Bean
public KeyResolver keyResolver() {
    return exchange -> Mono.just(
        exchange.getRequest().getRemoteAddress().getAddress().getHostAddress());
}
```

Spring Cloud Gateway's `RequestRateLimiter` uses a **Redis token-bucket** algorithm. Recommended settings for this project:

```yaml
spring:
  cloud:
    gateway:
      server:
        webflux:
          routes:
            - id: account-service
              uri: http://localhost:8081
              predicates: [ Path=/api/v1/accounts/** ]
              filters:
                - name: RequestRateLimiter
                  args:
                    redis-rate-limiter.replenishRate: 10   # tokens added per second
                    redis-rate-limiter.burstCapacity: 20   # max burst
                    redis-rate-limiter.requestedTokens: 1  # cost per request
                    key-resolver: "#{@keyResolver}"
            - id: transaction-service
              uri: http://localhost:8082
              predicates: [ Path=/api/v1/transactions/** ]
              filters:
                - name: RequestRateLimiter
                  args:
                    redis-rate-limiter.replenishRate: 10
                    redis-rate-limiter.burstCapacity: 20
                    key-resolver: "#{@keyResolver}"
  data:
    redis:
      host: localhost
      port: 6379
```

| Parameter | Value | Effect |
|---|---|---|
| `replenishRate` | 10 | **10 requests/second** sustained per IP (**600/min**, **36,000/hour**) |
| `burstCapacity` | 20 | Up to **20 requests** in a single burst |
| Over the limit | | `HTTP 429 Too Many Requests` with `X-RateLimit-*` headers |

### 2. Business: fraud velocity (per account)

The gateway caps an **IP** at 10 requests/second. The fraud engine separately caps each **account** at **5 transfers per minute**. A transfer above that cap isn't rejected; it **requires OTP verification**.

| Level | Key | Limit | When exceeded |
|---|---|---|---|
| Gateway | Client IP | 10 req/s, burst 20 | `429` rejected |
| Fraud engine | Account number | 5 tx / 60 s | OTP step-up |

---

## User flow

What the customer experiences, from opening an account to a completed, refunded or blocked transfer:

![User flow](docs/images/user-flow.png)

---

## Class diagram

The main classes of each service and how they depend on each other. Dotted `HTTP` arrows are cross-service Feign calls.

![Class diagram](docs/images/class-diagram.png)

### Layered architecture inside each service

```text
 ┌──────────────────────────┐
 │  Controller (REST)       │  ← @RestController, @Valid DTOs
 ├──────────────────────────┤
 │  Service (business)      │  ← Saga logic, fraud rules
 │  EventConsumer (Kafka)   │  ← @KafkaListener
 ├──────────────────────────┤
 │  Repository (JPA)        │  ← Spring Data JpaRepository
 │  Feign Client            │  ← cross-service HTTP
 │  KafkaTemplate / Redis   │  ← messaging & cache
 └──────────────────────────┘
```

---

## Database schema

![ER diagram](docs/images/er-diagram.png)

> The relationship between `transactions` and `accounts` is **logical**, not a database foreign key. In a microservices design each service owns its own data, so services link records by `account_number`.

---

## Kafka event map

![Kafka topics](docs/images/kafka-topics.png)

| Topic | Producer | Consumer(s) | Payload (key fields) | Purpose |
|---|---|---|---|---|
| `transaction.initiated` | Transaction | Fraud Detection | `transactionId, senderAccountNumber, receiverAccountNumber, amount, description` | Start the fraud check |
| `fraud.check.clean` | Fraud Detection | Transaction | `transactionId, isFraud=false` | Clean verdict → complete the transfer |
| `verification.required` | Fraud Detection | Transaction | `transactionId, accountNumber, amount, reason` | Suspicious → generate an OTP |
| `transaction.otp.generated` | Transaction | Notification | `transactionId, accountNumber, otp, amount, reason` | Send the OTP to the customer |
| `transaction.completed` | Transaction | Account, Notification | `transactionId, sender, receiver, amount` | Credit the receiver, confirm |
| `transaction.refunded` | Transaction | Notification | `transactionId, senderAccountNumber, amount, reason` | Tell the customer about the refund |
| `fraud.detected` | Transaction | Account | `accountNumber, transactionId, reason` | Block the account |

Consumer groups: `account-service-group`, `fraud-detection-group`. Messages are **keyed by `transactionId`**, which keeps all events for one transaction **in order on the same partition**.

---

## Redis key design

| Key pattern | Service | Value | TTL | Purpose |
|---|---|---|---|---|
| `fraud:velocity{accountNumber}` | Fraud Detection | counter | **60 s** | Velocity rule |
| `fraud:avg_amount{accountNumber}` | Fraud Detection | decimal | none | Running average amount |
| `verification otp : {transactionId}` | Transaction | 6-digit OTP | **5 min** | Step-up verification |
| `request_rate_limiter.{ip}.tokens` / `.timestamp` | API Gateway | token bucket | auto | Rate limiting |

---

## REST API reference

Base URLs: through the gateway `http://localhost:8080`, or directly to a service (`:8081`, `:8082`).

### Account Service: `/api/v1/accounts`

| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/api/v1/accounts` | Create an account |
| `GET` | `/api/v1/accounts/{accountNumber}` | Get account details |
| `GET` | `/api/v1/accounts/{accountNumber}/balance` | Get balance |
| `PUT` | `/api/v1/accounts/{accountNumber}/block` | Block an account |
| `PUT` | `/api/v1/accounts/{accountNumber}/deduct?amount=` | **Saga step 1**: debit (internal) |
| `PUT` | `/api/v1/accounts/{accountNumber}/credit?amount=` | **Saga step 3/4**: credit or refund (internal) |

**Create an account**

```bash
curl -X POST http://localhost:8081/api/v1/accounts \
  -H "Content-Type: application/json" \
  -d '{
        "accountHolderName": "Jane Doe",
        "email": "jane.doe@example.com",
        "phone": "+212600000000",
        "accountType": "SAVINGS",
        "initialDeposit": 5000.00
      }'
```

```json
{
  "id": "6f1c2b0e-8d3a-4e7f-9b2a-1c5d7e9f0a12",
  "accountNumber": "004815162342",
  "accountHolderName": "Jane Doe",
  "email": "jane.doe@example.com",
  "phone": "+212600000000",
  "accountType": "SAVINGS",
  "status": "ACTIVE",
  "balance": 5000.00,
  "dailyTransactionLimit": 100000,
  "createdAt": "2026-12-08T10:15:30"
}
```

Validation rules: `accountHolderName`, `email`, `phone` are required. `email` must be a valid address and unique. `accountType` is required. `initialDeposit` must be **positive**.

### Transaction Service: `/api/v1/transactions`

| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/api/v1/transactions/transfer` | Start a transfer (**Saga start**) |
| `GET` | `/api/v1/transactions/{transactionId}` | Get a transaction |
| `GET` | `/api/v1/transactions/account/{accountNumber}` | Transaction history (newest first) |
| `POST` | `/api/v1/transactions/{transactionId}/verify?otp=` | Verify the OTP for a suspicious transfer |

**Start a transfer**

```bash
curl -X POST http://localhost:8082/api/v1/transactions/transfer \
  -H "Content-Type: application/json" \
  -d '{
        "senderAccountNumber": "004815162342",
        "receiverAccountNumber": "000000000042",
        "amount": 250.00,
        "description": "Rent share"
      }'
```

```json
{
  "id": "a3e1f6c2-...",
  "senderAccountNumber": "004815162342",
  "receiverAccountNumber": "000000000042",
  "amount": 250.00,
  "type": "TRANSFER",
  "status": "PROCESSING",
  "referenceNumber": "7b9e2d4c-...",
  "createdAt": "2026-12-08T10:20:00"
}
```

**Verify an OTP**

```bash
curl -X POST "http://localhost:8082/api/v1/transactions/a3e1f6c2-.../verify?otp=482913"
```

### Health checks (all services)

```bash
curl http://localhost:8081/actuator/health   # {"status":"UP"}
```

---

## Project structure

```text
Banking-System-With-Fraud-Detection-Java-Microservices/
├── docker-compose.yml               # Kafka, ZooKeeper, Redis, MySQL
├── docs/
│   ├── diagrams/                    # Mermaid sources (*.mmd), editable
│   └── images/                      # Rendered diagrams (*.png) used in this README
├── api-gateway/                     # Spring Cloud Gateway + rate limiter
│   └── src/main/java/.../config/RateLimiterConfig.java
├── account-service/                 # Accounts, balances, debit/credit/block
│   └── src/main/java/com/banking/accountservice/
│       ├── controller/AccountController.java
│       ├── dto/{CreateAccountRequest, AccountResponse}.java
│       ├── entity/{Account, AccountStatus, AccountType}.java
│       ├── repository/AccountRepository.java
│       └── service/{AccountService, AccountEventConsumer}.java
├── transaction-service/             # Saga orchestrator, OTP, refunds
│   └── src/main/java/com/banking/transactionservice/
│       ├── client/AccountServiceClient.java        # Feign
│       ├── controller/TransactionController.java
│       ├── dto/{TransferRequest, TransactionResponse}.java
│       ├── entity/{Transaction, TransactionStatus, TransactionType}.java
│       ├── event/{TransactionInitiatedEvent, TransactionCompletedEvent}.java
│       ├── repository/TransactionRepository.java
│       └── service/{TransactionService, TransactionEventConsumer}.java
├── fraud-detection-service/         # 3-rule fraud engine
│   └── src/main/java/com/banking/frauddetectionservice/
│       ├── client/AccountServiceClient.java        # Feign
│       ├── model/FraudCheckResult.java
│       └── service/{FraudDetectionService, FraudDetectionEventConsumer}.java
├── notification-service/            # OTP & alert notifications
│   └── src/main/java/.../service/NotificationService.java
└── payment-service/                 # Payments (scaffold)
```

Each service is a **standalone Maven project** with its own `pom.xml` and Maven Wrapper (`mvnw` / `mvnw.cmd`).

---

## Getting started

### 1. Prerequisites

| Tool | Version | Check with |
|---|---|---|
| **JDK** | **17+** | `java -version` |
| **Docker** + **Docker Compose** | Docker 20+ / Compose v2 | `docker --version` · `docker compose version` |
| **Git** | any | `git --version` |
| Maven | *optional*: every service ships a Maven Wrapper | `./mvnw -v` |
| curl / Postman | *optional*: for calling the API | |

Free ports: **2181, 3306, 6379, 9092** (infrastructure) and **8080–8085** (services).

### 2. Clone the repository

```bash
git clone https://github.com/Zineb06/Banking-System-With-Fraud-Detection-Java-Microservices.git
cd Banking-System-With-Fraud-Detection-Java-Microservices
```

### 3. Start the infrastructure (Kafka, ZooKeeper, Redis, MySQL)

```bash
docker compose up -d
docker compose ps        # all 4 containers should be "running"
```

| Container | Image | Host port | Credentials |
|---|---|---|---|
| `zookeeper` | `confluentinc/cp-zookeeper:7.4.0` | *(internal)* 2181 | n/a |
| `kafka` | `confluentinc/cp-kafka:7.4.0` | **9092** | n/a (topics are auto-created) |
| `mysql` | `mysql:8.0` | **3306** | `root` / `root` |
| `redis` | `redis:latest` | **6379** | n/a |

The `account_db` database is **created automatically** on first start (`createDatabaseIfNotExist=true`). Tables are generated by Hibernate (`ddl-auto: update`).

### 4. Build all services

**Linux / macOS / Git Bash**

```bash
for svc in api-gateway account-service transaction-service fraud-detection-service notification-service payment-service; do
  (cd "$svc" && ./mvnw clean package -DskipTests)
done
```

**Windows (PowerShell)**

```powershell
"api-gateway","account-service","transaction-service","fraud-detection-service","notification-service","payment-service" |
  ForEach-Object { Push-Location $_; .\mvnw.cmd clean package -DskipTests; Pop-Location }
```

### 5. Run the services

Open **one terminal per service** and start them **in this order** (the services that others depend on come first):

```bash
# 1 - Account Service       (port 8081)
cd account-service          && ./mvnw spring-boot:run

# 2 - Transaction Service   (port 8082)
cd transaction-service      && ./mvnw spring-boot:run

# 3 - Fraud Detection       (port 8083)
cd fraud-detection-service  && ./mvnw spring-boot:run -Dspring-boot.run.arguments=--server.port=8083

# 4 - Notification Service  (port 8085)
cd notification-service     && ./mvnw spring-boot:run

# 5 - Payment Service       (port 8084)
cd payment-service          && ./mvnw spring-boot:run -Dspring-boot.run.arguments=--server.port=8084

# 6 - API Gateway           (port 8080)
cd api-gateway              && ./mvnw spring-boot:run
```

You can also run the packaged JARs:

```bash
java -jar account-service/target/account-service-*.jar
```

### 6. Check that everything is up

```bash
curl http://localhost:8081/actuator/health
curl http://localhost:8082/actuator/health
curl http://localhost:8085/actuator/health
```

### 7. Try the full flow

```bash
# a) create two accounts, and note both accountNumbers
curl -X POST localhost:8081/api/v1/accounts -H "Content-Type: application/json" \
  -d '{"accountHolderName":"Alice","email":"alice@example.com","phone":"0600000001","accountType":"SAVINGS","initialDeposit":1000}'
curl -X POST localhost:8081/api/v1/accounts -H "Content-Type: application/json" \
  -d '{"accountHolderName":"Bob","email":"bob@example.com","phone":"0600000002","accountType":"CURRENT","initialDeposit":500}'

# b) a normal transfer → COMPLETED
curl -X POST localhost:8082/api/v1/transactions/transfer -H "Content-Type: application/json" \
  -d '{"senderAccountNumber":"<ALICE>","receiverAccountNumber":"<BOB>","amount":50}'

# c) a suspicious transfer (> 90 % of balance) → PENDING_VERIFICATION + OTP
curl -X POST localhost:8082/api/v1/transactions/transfer -H "Content-Type: application/json" \
  -d '{"senderAccountNumber":"<ALICE>","receiverAccountNumber":"<BOB>","amount":900}'

# d) read the OTP from Redis (dev only) and verify it
docker exec -it redis redis-cli KEYS "verification*"
curl -X POST "localhost:8082/api/v1/transactions/<TX_ID>/verify?otp=<OTP>"
```

### Useful infrastructure commands

```bash
# Kafka: list topics / watch a topic live
docker exec -it kafka kafka-topics --bootstrap-server localhost:9092 --list
docker exec -it kafka kafka-console-consumer --bootstrap-server localhost:9092 \
  --topic transaction.initiated --from-beginning

# Redis: inspect fraud counters
docker exec -it redis redis-cli KEYS "fraud:*"

# MySQL: inspect tables
docker exec -it mysql mysql -uroot -proot -e "USE account_db; SELECT account_number, status, balance FROM accounts;"

# Stop everything (add -v to also delete the MySQL volume)
docker compose down
```

---

## Configuration reference

| Property | Service | Default | Description |
|---|---|---|---|
| `server.port` | all | 8081 / 8082 / 8085 | HTTP port |
| `spring.datasource.url` | account, transaction | `jdbc:mysql://localhost:3306/account_db?createDatabaseIfNotExist=true` | MySQL URL |
| `spring.datasource.username` / `password` | account, transaction | `root` / `root` | MySQL credentials |
| `spring.jpa.hibernate.ddl-auto` | account, transaction | `update` | Schema management |
| `spring.kafka.bootstrap-servers` | all event services | `localhost:9092` | Kafka broker |
| `spring.kafka.consumer.group-id` | | `account-service-group` / `fraud-detection-group` | Consumer group |
| `spring.data.redis.host` / `port` | transaction, fraud, gateway | `localhost` / `6379` | Redis |
| `account.service.url` | transaction, fraud | `http://localhost:8081` | Feign target |
| `fraud.max-transactions-per-minute` | fraud | `5` | Velocity rule |
| `fraud.suspicious-amount-multiplier` | fraud | `5` | Amount spike rule |
| `fraud.max-balance-percentage` | fraud | `0.90` | Balance drain rule |
| `management.endpoints.web.exposure.include` | all | `health,info` | Actuator endpoints |

Any property can be overridden with an **environment variable** (`SPRING_DATASOURCE_URL`, `SPRING_KAFKA_BOOTSTRAP_SERVERS`, `SPRING_DATA_REDIS_HOST`, …) or on the command line (`--server.port=9000`).

---

## Deploying with Docker

Today `docker-compose.yml` starts **only the infrastructure**. To containerize the services too, add a `Dockerfile` to each one:

```dockerfile
# <service>/Dockerfile
FROM eclipse-temurin:17-jdk AS build
WORKDIR /app
COPY . .
RUN ./mvnw -q clean package -DskipTests

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
```

Then add the services to `docker-compose.yml`. Inside the Docker network, use **container names** instead of `localhost`, and the **internal Kafka listener `kafka:29092`**:

```yaml
  account-service:
    build: ./account-service
    ports: ["8081:8081"]
    environment:
      SPRING_DATASOURCE_URL: jdbc:mysql://mysql:3306/account_db?createDatabaseIfNotExist=true
      SPRING_KAFKA_BOOTSTRAP_SERVERS: kafka:29092
    depends_on: [mysql, kafka]
    networks: [banking-network]

  transaction-service:
    build: ./transaction-service
    ports: ["8082:8082"]
    environment:
      SPRING_DATASOURCE_URL: jdbc:mysql://mysql:3306/account_db?createDatabaseIfNotExist=true
      SPRING_KAFKA_BOOTSTRAP_SERVERS: kafka:29092
      SPRING_DATA_REDIS_HOST: redis
      ACCOUNT_SERVICE_URL: http://account-service:8081
    depends_on: [mysql, kafka, redis, account-service]
    networks: [banking-network]

  fraud-detection-service:
    build: ./fraud-detection-service
    ports: ["8083:8083"]
    environment:
      SERVER_PORT: 8083
      SPRING_KAFKA_BOOTSTRAP_SERVERS: kafka:29092
      SPRING_DATA_REDIS_HOST: redis
      ACCOUNT_SERVICE_URL: http://account-service:8081
    depends_on: [kafka, redis, account-service]
    networks: [banking-network]
```

```bash
docker compose up -d --build
```

### Production checklist

- [ ] Move credentials (`root/root`) into secrets or environment variables
- [ ] Set `ddl-auto: validate` and manage the schema with Flyway or Liquibase
- [ ] Run Kafka with replication factor 3 (currently `1`) and Redis with persistence or Sentinel
- [ ] Add authentication (Spring Security + OAuth2/JWT) at the gateway
- [ ] Add service discovery (Eureka/Consul) and centralized config
- [ ] Add observability: Micrometer + Prometheus + Grafana, plus distributed tracing (Zipkin/Tempo)
- [ ] Add resilience: Resilience4j circuit breakers on Feign clients and a dead-letter topic for Kafka

---

## Roadmap & known issues

This project is **under active development**. Planned work and the gaps currently known in the code:

**Wiring and configuration**
- [ ] **API Gateway**: add the `routes` and the `RequestRateLimiter` filter to `application.yaml` (the IP `KeyResolver` bean already exists)
- [ ] **account-service / transaction-service YAML**: `jpa` and `kafka` must be nested under `spring:`. Fix the datasource URL in transaction-service (`jdbc:mysql//` → `jdbc:mysql://`)
- [ ] **fraud-detection-service YAML**: add `server.port`, `spring.kafka.*` and `account.service.url`
- [ ] **notification-service YAML**: fix the indentation under `spring.kafka.consumer`

**Saga and event flow**
- [ ] `FraudDetectionService`: publish `fraud.check.clean` in an `else` branch (it is currently inside the suspicious branch)
- [ ] `TransactionEventConsumer.consumeFraudCheckCleanResult`: add `@KafkaListener(topics = "fraud.check.clean")` and complete the transaction in `processCleanResult`
- [ ] `AccountEventConsumer`: align the topic name `transaction_completed` → `transaction.completed`, and add `@KafkaListener(topics = "fraud.detected")`
- [ ] `blockAccountAndCompensate`: send the sender account number (not the transaction id) as `accountNumber`

**REST endpoints**
- [ ] `AccountController.creditBalance`: add `@PutMapping("/{accountNumber}/credit")`
- [ ] `TransactionController`: change `/transfer` from `@GetMapping` to `@PostMapping`, and map `verifyOTP` (`@PostMapping("/{transactionId}/verify")`)

**Features**
- [ ] Finish the **Notification Service** (`sendAlert` with JavaMailSender/SMS)
- [ ] Build the **Payment Service** business logic
- [ ] Enforce the **daily transaction limit** (stored, not yet checked)
- [ ] Global exception handling (`@ControllerAdvice`) with proper HTTP status codes
- [ ] Unit and integration tests (Testcontainers for Kafka/MySQL/Redis)
- [ ] OpenAPI / Swagger UI documentation

---

## Contributing

1. Fork the repository
2. Create a feature branch: `git checkout -b feat/my-feature`
3. Commit using [Conventional Commits](https://www.conventionalcommits.org/): `feat: …`, `fix: …`, `docs: …`
4. Push and open a Pull Request against `main`

### Editing the diagrams

The diagrams are written in [Mermaid](https://mermaid.js.org/). Edit the sources in [`docs/diagrams/`](docs/diagrams/), then re-render them:

```bash
npx -p @mermaid-js/mermaid-cli mmdc -i docs/diagrams/saga-sequence.mmd -o docs/images/saga-sequence.png -s 2 -b white
```

---

<div align="center">

**Built by [Zineb06](https://github.com/Zineb06)** · Java 17 · Spring Boot 4 · Kafka · Redis · MySQL

If you find this project useful, please give it a star!

</div>
