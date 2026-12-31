# FinSight

**An event-driven personal finance platform built as a microservices system in Java 21 / Spring Boot — with an AI assistant that answers questions about your own money.**

[![CI](https://github.com/wassimhajjijunior/finsight/actions/workflows/ci.yml/badge.svg)](https://github.com/wassimhajjijunior/finsight/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-blue)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1-green)
![Spring Cloud](https://img.shields.io/badge/Spring%20Cloud-2025.1-green)
![Spring AI](https://img.shields.io/badge/Spring%20AI-2.0-purple)
![Docker](https://img.shields.io/badge/Docker-Compose-blue)

---

## Table of contents

- [What it does](#what-it-does)
- [Architecture](#architecture)
- [Why microservices](#why-microservices)
- [Services](#services)
- [Tech stack](#tech-stack)
- [Quick start](#quick-start)
- [What is verified](#what-is-verified)
- [Design decisions and trade-offs](#design-decisions-and-trade-offs)
- [Project structure](#project-structure)
- [Testing and CI](#testing-and-ci)
- [Known limitations](#known-limitations)
- [Roadmap](#roadmap)
- [Further reading](#further-reading)

---

## What it does

Users register, open accounts, record transactions, and set category budgets.
When money moves, the system reacts asynchronously: the transaction is published as
an event, the account balance and affected budgets are updated, notifications are
emailed, and the transaction is indexed for semantic retrieval by the AI assistant.

The assistant answers questions like *"how much did I spend on food?"* by calling
live services through **LLM tool calling**, and — when a funded embedding provider is
configured — augments answers with **retrieval** over the user's indexed history.

---

## Architecture

```
                            ┌──────────────────┐
             HTTP           │   api-gateway    │  JWT validation
        ┌──────────────────▶│  Spring Cloud    │  correlation ID
        │                   │     Gateway      │  structured logging
        │                   └────────┬─────────┘
        │                            │  lb://  (Eureka discovery)
        │      ┌───────────────┬─────┴────────┬───────────────┐
        │      ▼               ▼              ▼               ▼
        │  ┌────────┐   ┌────────────┐  ┌──────────┐   ┌──────────┐
        │  │  auth  │   │  account   │  │transaction│   │  budget  │
        │  │service │   │  service   │  │  service  │   │ service  │
        │  └───┬────┘   └─────┬──────┘  └────┬─────┘   └────┬─────┘
        │      │              │              │              │
        │  ┌───▼───┐      ┌───▼────┐    ┌────▼─────┐   ┌────▼─────┐
        │  │auth-db│      │account │    │transaction│   │ budget-db│
        │  │  PG   │      │  -db   │    │   -db     │   │    PG    │
        │  └───────┘      └────────┘    └────┬──────┘   └────┬─────┘
        │                                    │               │
        │                              transactional     transactional
        │                                 outbox            outbox
        │                                    │               │
        │                              ┌─────▼───────────────▼─────┐
        │                              │           Kafka           │
        │                              └─────┬───────────────┬─────┘
        │                                    │               │
        │                              ┌─────▼─────┐   ┌─────▼──────────┐
        │                              │ai-service │   │notification-   │
        │                              │   RAG     │   │   service      │
        │                              └─────┬─────┘   └────────────────┘
        │                                    │
        │                              ┌─────▼─────┐
        │                              │  ai-db    │
        │                              │ pgvector  │
        │                              └───────────┘
        │
   ┌────▼─────┐
   │  client  │
   └──────────┘

  Observability: Prometheus · Grafana · Zipkin · Loki / Promtail
```

`account-service` and `budget-service` also consume `transaction.created` from Kafka, to
update balances and budgets. `account-service` calls an external bank for payments; in
Compose, `bank-simulator` plays that bank.

---

## Why microservices

This project follows the decomposition and reliability patterns described in
Chris Richardson's *Microservices Patterns*. The interesting part is not the number
of services — it is the invariants each pattern protects.

**The honest starting point:** for a single-user finance tracker, a modular monolith
would be simpler, faster, and cheaper to operate. This repository exists partly to
make that trade-off visible. The operational cost is real: six databases, a broker,
discovery, and a gateway must all be healthy before a user can record a coffee.

**Decomposition by business capability.** Auth, accounts, transactions, budgets,
notifications, and AI are separate bounded contexts that own their data.
`account-service` owns balances; `transaction-service` owns ledger entries. No
service reads another's tables.

**Database per service.** Six PostgreSQL databases, one per domain. This is the
single most important constraint: cross-service joins become impossible, so every
cross-boundary read must be an explicit API call or an event. That friction is the
point — it makes coupling visible early.

**Transactional outbox.** A business change and its event must commit atomically, and
you cannot atomically write to PostgreSQL and Kafka. So the write path inserts an
`outbox_events` row in the *same* transaction as the business change. A relay polls
unpublished rows, publishes them, and marks them published only on success. This
trades latency for guaranteed delivery, and removes the need for a distributed
transaction.

**Idempotent consumers.** Kafka gives at-least-once delivery, so duplicates are
normal, not exceptional. Consumers keep a `processed_events` table and skip event IDs
they have already handled. Correctness lives in the consumer, not the broker. An event
that keeps failing is retried with backoff, then moved to a dead-letter topic. Prometheus
raises an alert, and `scripts/replay-dead-letters.sh` sends the events back once the cause
is fixed.

**API gateway as trust boundary.** The gateway validates the JWT once, strips the
`Authorization` header, and injects `X-User-Id` / `X-User-Email` / `X-User-Role`.
Downstream services never parse tokens, so auth logic lives in exactly one place.

**One saga, where a transaction cannot reach.** A transfer between two accounts of the same
user is one local transaction. A payment to another bank cannot be, so it is a saga: take
the money, ask the bank, and give the money back if the bank refuses. A failed embedding or
email needs no saga, because it does not undo a recorded transaction.

---

## Services

| Service | Responsibility | Data store |
|---|---|---|
| `api-gateway` | Edge routing, JWT validation, rate limiting, correlation IDs | Redis |
| `auth-service` | Registration, login, JWT issuance, refresh-token rotation | `auth-db` + Redis |
| `account-service` | Accounts, balances updated from transaction events, transfers, payments to another bank | `account-db` |
| `transaction-service` | Transaction ledger, outbox relay, spending aggregation | `transaction-db` |
| `budget-service` | Budgets updated from transaction events, threshold alerts, outbox relay | `budget-db` |
| `ai-service` | LLM chat, tool calling, embeddings, Kafka indexing | `ai-db` (pgvector) |
| `notification-service` | Kafka consumers, transactional email | `notification-db` |
| `eureka-server` | Service discovery | — |
| `config-server` | Optional centralized configuration | — |
| `bank-simulator` | Plays an external bank, for demos | memory |

---

## Tech stack

| Area | Choice |
|---|---|
| Language / runtime | Java 21 |
| Framework | Spring Boot 4.1, Spring Cloud 2025.1.2 |
| AI | Spring AI 2.0, Groq (chat), HuggingFace Inference (embeddings) |
| Data | PostgreSQL 15/16, pgvector, Redis 7, Flyway |
| Messaging | Apache Kafka, transactional outbox, idempotent consumers |
| Resilience | Resilience4j circuit breakers and timeouts between services, to the bank and to Hugging Face; saved retries for payments; Kafka retries and dead-letter topics |
| Observability | Micrometer, Prometheus, Grafana, Zipkin, Loki / Promtail |
| Packaging | Multi-stage Docker builds, Docker Compose |
| CI | GitHub Actions |

---

## Quick start

Requirements: Docker Desktop with Compose v2 and roughly 8 GB of free RAM.

```bash
# 1. Provide the required secrets (never commit these)
export JWT_SECRET="$(openssl rand -base64 32)"
export GROQ_API_KEY="gsk_..."
export HF_API_KEY="hf_..."

# 2. Build and start the platform
docker compose up -d --build

# 3. Wait for services to register, then check the gateway
curl http://localhost:8080/actuator/health
```

PowerShell equivalent:

```powershell
$bytes = New-Object byte[] 32
[System.Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
$env:JWT_SECRET = [Convert]::ToBase64String($bytes)
$env:GROQ_API_KEY = "gsk_..."
$env:HF_API_KEY   = "hf_..."
docker compose up -d --build
```

> The stack is self-contained: `SPRING_CLOUD_CONFIG_ENABLED=false` disables the
> optional Config Server import, and all configuration is injected through
> environment variables. No external configuration repository is required to run it.

### First request

```bash
# register (public route, no token required)
curl -X POST http://localhost:8080/api/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"email":"me@example.com","password":"StrongPass123!","firstName":"A","lastName":"B"}'

# authenticated call — replace <token> with the accessToken from the response
curl http://localhost:8080/api/accounts \
  -H "Authorization: Bearer <token>"

# move money between two of your accounts; send the same key again when retrying
curl -X POST http://localhost:8080/api/accounts/<from-account-id>/transfers \
  -H "Authorization: Bearer <token>" \
  -H "Idempotency-Key: <a-new-uuid>" \
  -H 'Content-Type: application/json' \
  -d '{"toAccountId":"<to-account-id>","amount":25}'

# pay someone at another bank: the answer is 202 with the status PENDING
curl -X POST http://localhost:8080/api/accounts/<account-id>/payments \
  -H "Authorization: Bearer <token>" \
  -H "Idempotency-Key: <a-new-uuid>" \
  -H 'Content-Type: application/json' \
  -d '{"recipientIban":"FR7630006000011234567890189","amount":30}'

# then follow it until it is COMPLETED or REFUNDED
curl http://localhost:8080/api/accounts/<account-id>/payments/<payment-id> \
  -H "Authorization: Bearer <token>"
```

The end of the IBAN chooses what the simulated bank does:

| IBAN ends with | What happens | Result |
|---|---|---|
| `0002` | the bank refuses | `REFUNDED` |
| `0003` | the bank pays, but answers too late | `COMPLETED` after a retry, paid once |
| `0004` | the bank is down for the first request | `COMPLETED` after a retry |
| anything else | the bank accepts | `COMPLETED` |

### Endpoints

| What | URL |
|---|---|
| API gateway | http://localhost:8080 |
| Eureka dashboard | http://localhost:8761 |
| Prometheus | http://localhost:9090 |
| Grafana (`admin` / `admin`) | http://localhost:3000 |
| Zipkin | http://localhost:9411 |
| Mailhog (captured email) | http://localhost:8025 |
| Kafka UI | http://localhost:8090 |

The other services publish no port: they trust the identity headers set by the gateway,
so they must only be reachable through it.

---

## What is verified

These behaviours were exercised against the running Docker Compose stack, not just
compiled:

| Check | Result |
|---|---|
| All 7 application services register with Eureka | ✅ |
| Prometheus scrapes every service | ✅ 8/8 targets `up` |
| Grafana provisions the dashboard as code | ✅ |
| Register and login through the gateway | ✅ `201` + JWT |
| Create account and transaction through the gateway | ✅ |
| Transaction committed and outbox event published | ✅ `published = true` |
| Kafka → `notification-service` → email delivered to Mailhog | ✅ |
| Kafka → `ai-service` consumes the event | ✅ |
| AI assistant answers using live data via tool calling | ✅ returned the real transaction |
| Flyway migrations apply on startup (`V1`, `V2`) | ✅ |

Two defects found and fixed while bringing this up, both worth recording:

1. **Spring Cloud Gateway 5.x moved route configuration** to
   `spring.cloud.gateway.server.webflux.routes`. Routes declared under the old path
   are silently ignored and every request returns 404.
2. **`eureka.client.serviceUrl` is a `Map`, and map keys are case-sensitive.**
   Environment-variable binding uppercases the key to `DEFAULTZONE`, so Eureka's
   lookup for `defaultZone` misses and every client silently falls back to
   `localhost`. Setting it in YAML preserves the case.

Both are examples of the same lesson: in distributed systems, failure is usually
silent.

---

## Design decisions and trade-offs

**Database per service** — prevents accidental cross-domain joins and forces explicit
contracts. Cost: no ad-hoc cross-domain reporting.

**Transactional outbox instead of dual writes** — guarantees "business change
committed ⇒ event will eventually publish". Cost: polling latency, plus the outbox
table must be cleaned (sent events are deleted after 7 days). Debezium CDC would remove
the polling; the trade-off is documented rather than hidden.

**At-least-once delivery plus consumer deduplication** — simpler and more robust than
attempting exactly-once semantics across a broker and a database.

**JWT at the edge, identity headers inside** — one validation point, no token parsing
scattered across services. Cost: services must not be reachable except through the
gateway.

**Spring AI with a custom embedding adapter** — the HuggingFace starter in this
version ships no embedding model, so the service implements `EmbeddingModel` against
the inference HTTP API. This keeps the stack single-language at the cost of owning
that adapter.

**Observability** — every service exposes Prometheus metrics, and the gateway assigns and
logs a correlation ID per request. Tracing and central logs are only partly wired; see
[Known limitations](#known-limitations).

The reasoning behind the main choices is in [docs/decisions.md](docs/decisions.md).

---

## Project structure

```
finsight/
├── api-gateway/            # Spring Cloud Gateway (WebFlux), JWT filter chain
├── auth-service/           # JWT issuance, refresh-token rotation in Redis
├── account-service/        # accounts, balances, transfers, payment saga
├── transaction-service/    # ledger + transactional outbox
├── budget-service/         # budgets + outbox + threshold alerts
├── ai-service/             # LLM chat, tool calling, embeddings, Kafka consumer
├── notification-service/   # Kafka consumers + Thymeleaf email
├── eureka-server/          # service discovery
├── config-server/          # optional centralized config
├── bank-simulator/         # plays an external bank, for demos
├── contracts/              # one example of each event, checked by its sender and receivers
├── scripts/                # replay of dead letters
├── infrastructure/
│   ├── prometheus/         # scrape configuration and alerts
│   ├── grafana/            # dashboards-as-code provisioning
│   └── promtail/           # log shipping
├── docs/decisions.md       # design decisions and their trade-offs
├── docker-compose.yml
└── .github/workflows/ci.yml
```

Each service follows the same internal layout:

```
src/main/java/com/finsight/<service>/
├── controller/   # HTTP endpoints only
├── service/      # business logic
├── repository/   # persistence
├── client/       # Feign clients
├── entity/       # ORM models
├── dto/          # request/response shapes
└── exception/    # structured error handling
```

---

## Testing and CI

GitHub Actions runs four jobs on every push and pull request:

1. **Build** — compiles and packages all modules.
2. **Tests** — every test in every module.
3. **Secret scan** — gitleaks over tracked files.
4. **Images** — builds every service image once the tests pass, and publishes to GHCR
   on `main`.

Run the tests locally (Docker must be running):

```bash
mvn test                                # everything
mvn test -DexcludedGroups=integration   # only the fast tests, no Docker
```

Integration tests start one service with a real PostgreSQL, Kafka or Redis in
[Testcontainers](https://java.testcontainers.org/), using the image versions from
`docker-compose.yml`. Other services are replaced by a stub. They cover:

| Service | What is tested |
|---|---|
| `api-gateway` | forged identity headers, invalid tokens, login rate limit, short DNS cache |
| `auth-service` | single-use refresh tokens and unique emails under simultaneous requests |
| `account-service` | account ownership, balances with duplicate and simultaneous events, transfers, payments when the bank refuses, is late or is down |
| `transaction-service` | spending totals, transaction and event saved together, event sent to Kafka once with several instances, `account-service` slow or down |
| `budget-service` | updates from events, duplicates, retries, dead letters, circuit breaker, row lock |
| `notification-service` | one email per event, failed emails recorded and retried, dead letters |
| `ai-service` | indexing once per event, retry, search limited to the user's own data, chat history, models slow or down |

---

## Known limitations

Stated plainly, because the value of this repository is honesty about what it
demonstrates.

- **Semantic retrieval is disabled in the default demo.** The embedding provider is
  HuggingFace Inference, and the demo account has no inference credits. The assistant
  therefore answers through tool calling against live services (verified working),
  while retrieval degrades gracefully to an empty context. A funded `HF_API_KEY`
  re-enables RAG with no code change.
- **No RAG evaluation harness.** Retrieval quality is not measured. A golden set with
  recall@k and faithfulness scoring is the highest-value missing piece.
- **No Kubernetes or GitOps.** Deployment is Docker Compose. Images exist and CI
  publishes them; the next step is `kind`/`k3d` → manifests → Argo CD.
- **RBAC is propagated but not enforced.** The role claim reaches services as a
  header, but no endpoint checks it yet.
- **Balances start with the events still in Kafka.** Transactions older than the topic are
  not counted, and nothing compares a balance with the sum of its transactions.
- **`TRANSFER` transactions do not move money.** They name one account and no destination.
  Use the transfer endpoint, which moves money between two accounts of the same user.
- **Transfers and payments are not in the transaction history.** They change the balance,
  but `transaction-service` and the budgets do not know about them.
- **A payment can stay `PENDING` for as long as the bank gives no decision.** It is retried
  every 10 minutes at most, but nobody is alerted.
- **The Groq call has a timeout and one retry, but no circuit breaker.** During an outage,
  each chat request can wait about a minute before its error.
- **No test runs all services together.** Each service is tested alone. The events between
  them are checked against `contracts/`, but the HTTP calls between services are not. The AI
  chat with a real model is not tested either.
- **Tracing covers `ai-service` only.** The other services lack the Spring Boot 4 Zipkin
  starter, and no service reads the correlation ID set by the gateway.
- **Logs do not reach Loki.** Promtail reads files that the services do not write in
  Compose, and Grafana has no Loki datasource.
- **Alerts are only visible in Prometheus** (http://localhost:9090/alerts). There is no
  Alertmanager, so nobody receives a message. Dead letters are replayed by hand.
- **`config-server` points at an external Git repository** and is disabled in the
  Compose stack.

---

## Roadmap

| Phase | Focus | Status |
|---|---|---|
| 0 | Microservices, database per service, outbox, idempotent consumers, gateway | ✅ done |
| 1 | Containerization, Compose stack, CI | ✅ done |
| 2 | Integration tests with real databases and Kafka | ✅ done |
| 3 | Balances, transfers, and a payment saga | ✅ done |
| 4 | Kafka reliability and resilience between services | ✅ done |
| 5 | Security hardening: RBAC enforcement, CORS, secret management | ⬜ next |
| 6 | Web frontend with Angular, through the gateway only | ⬜ planned |
| 7 | Observability: metrics, dashboards, tracing, log correlation | 🟡 partial |
| 8 | Kubernetes manifests, GitOps delivery, load tests with k6 | ⬜ planned |
| 9 | RAG evaluation harness and quality gates | ⬜ planned |

---

## Further reading

- Chris Richardson, *Microservices Patterns* — decomposition, database per service,
  sagas, transactional outbox, API composition
- [microservices.io](https://microservices.io/patterns/) — pattern catalogue
- [Spring AI reference](https://docs.spring.io/spring-ai/reference/)
- [Transactional outbox pattern](https://microservices.io/patterns/data/transactional-outbox.html)
- [Docker multi-stage builds](https://docs.docker.com/build/building/multi-stage/)

---

## License

No license file is included yet. If you intend to reuse this code, open an issue and
I will add one.
