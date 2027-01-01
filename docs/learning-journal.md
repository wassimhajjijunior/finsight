# Learning journal

What I learned while building FinSight: the problem, the decision, how to explain it,
and where to study it. [decisions.md](decisions.md) is the short version.

**How to use it.** Read one topic, open the code it points to, then close the file and
say the 30-second answer out loud. Tick the box only when that works without looking.

## Progress

Step 0, core fixes:

- [ ] 1. Event-driven updates and the outbox
- [ ] 2. Idempotent consumers
- [ ] 3. Retries and dead-letter topics
- [ ] 4. Transaction propagation
- [ ] 5. Circuit breaker, and when not to use a fallback
- [ ] 6. Race conditions and atomic operations
- [ ] 7. Access tokens and refresh tokens
- [ ] 8. The gateway as a trust boundary
- [ ] 9. Date ranges

Step 1, tests:

- [ ] 10. What to test in a microservice, and with what
- [ ] 11. Testing Kafka and simultaneous requests
- [ ] 12. Proving that a test can fail

Step 2, events and sagas:

- [ ] 13. Account balances: adding once, and lost updates
- [ ] 14. Transfers: when a saga is not needed, and deadlocks
- [ ] 15. Idempotency keys: a retry must not move money twice
- [ ] 16. The payment saga: undoing a step instead of rolling back
- [ ] 17. Timeouts: "I don't know" is not "it failed"
- [ ] 18. A crash test, and a bug in another service

Step 3, Kafka reliability:

- [ ] 19. Two relays, and a Kafka that doesn't answer
- [ ] 20. Dead letters: notice, fix, replay
- [ ] 21. Contracts between services

Step 4, resilience:

- [ ] 22. A slow service must not take your database connections
- [ ] 23. What must not open a circuit

Study order: 1, 2, 5, 4, 22, 23, 10, 13, 14, 15, 16, 17, 19, 20, 21, then the rest.

---

## 1. Event-driven updates and the outbox

**The problem.** A budget only changed when a client called `/refresh`. Also, the spending
total ignored the category, so a FOOD budget of 10 showed 915.

**The decision.** `transaction-service` saves the transaction and an event in the same
database transaction (the outbox). A job sends the event to Kafka. `budget-service`
receives it, asks `transaction-service` for the full total, and replaces the old one.

**Why not add the event's amount to the total?** It avoids an HTTP call, but Kafka can
deliver an event twice, and then the money is counted twice. Replacing a total with the
same total changes nothing.

**What it costs.** `budget-service` needs `transaction-service` to be up when it handles
the event. The budget is also a few seconds late (eventual consistency).

**Explain it in 30 seconds.**
> When a transaction is created, I write the event to an outbox table in the same database
> transaction, so I can't have one without the other. A relay publishes it to Kafka. The
> budget service treats the event as a signal that something changed, and recalculates the
> total from the source. That makes duplicates and out-of-order events harmless.

**Questions that usually follow.**
- *Why not call `kafkaTemplate.send()` right after saving?* The app can crash between the
  two. Then the transaction exists and the event doesn't. This is the dual-write problem.
- *Can the outbox send an event twice?* Yes. If the app stops after sending and before
  marking the row as published, the row is sent again. The outbox gives at-least-once
  delivery, so consumers must accept duplicates.
- *What happens with two instances of the service?* Each one locks different rows with
  `SELECT ... FOR UPDATE SKIP LOCKED`. See topic 19.
- *What is better than polling every 5 seconds?* Change data capture with Debezium, which
  reads the database log. It is faster, but it is one more system to run.

**Study.**
1. Video: [The Many Meanings of Event-Driven Architecture](https://www.youtube.com/watch?v=STKCRSUsyP0),
   Martin Fowler. Focus on the difference between *event notification* and
   *event-carried state transfer*. FinSight uses the first one here.
2. [Transactional outbox](https://microservices.io/patterns/data/transactional-outbox.html), the pattern page.
3. [Outbox lesson](https://developer.confluent.io/courses/microservices/the-transactional-outbox-pattern/), Confluent.

**In the code.** `TransactionService.createTransaction`, `OutboxRelayService`,
`budget-service/.../TransactionEventConsumer`, `BudgetService.recalculateSpending`.

---

## 2. Idempotent consumers

**The problem.** The consumer used the Kafka key to detect duplicates. The key is the
budget's ID, so the second alert of a budget looked like a duplicate and was dropped.

**The decision.** Use the `eventId` inside the message. It is inserted into
`processed_events` with `ON CONFLICT DO NOTHING`, in the same transaction as the work.

**Why not `SELECT`, then `INSERT`?** Two consumers can both read "not processed" before
either one inserts.

**What it costs.** One extra row per event. An email can still be sent twice if the app
stops after sending and before committing, because SMTP is not part of the transaction.

**Explain it in 30 seconds.**
> Kafka gives me at-least-once delivery, so my consumers must accept the same event twice.
> I store the event ID in the same transaction as the work. If the work fails, the ID rolls
> back too, and the retry is not mistaken for a duplicate. The Kafka key is for ordering;
> the event ID is for identity.

**Questions that usually follow.**
- *Why does `budget-service` have no `processed_events` check?* Its work is naturally
  idempotent: recalculating twice gives the same total.
- *Does Kafka have exactly-once?* Yes, for reading from Kafka and writing back to Kafka.
  It doesn't cover an email or another database.
- *Does the table grow forever?* Yes, for now. A cleanup job could delete rows older than
  the topic's retention time.

**Study.**
1. [Idempotent consumer](https://microservices.io/patterns/communication-style/idempotent-consumer.html), the pattern page.

**In the code.** `notification-service/.../ProcessedEvents`.

---

## 3. Retries and dead-letter topics

**The problem.** When the mail server was down, an event was tried 10 times at once, then
lost, with no trace.

**The decision.** Retry after 1, 3, 9 and 27 seconds. If it still fails, move the event to
`<topic>-dlt`. A malformed event goes there directly, because retrying can't repair it.

**Why not Spring's `@RetryableTopic`?** It doesn't block the other events, but it loses
their order and adds a topic per retry level.

**What it costs.** One failing event holds up its partition for 40 seconds. Someone must also
notice the dead letters: see topic 20.

**Explain it in 30 seconds.**
> I separate failures that can heal from failures that can't. A mail server that is down
> may come back, so I retry with growing delays. A malformed message will never work, so it
> goes straight to the dead-letter topic. Nothing is lost, and one bad event can't block
> the topic forever.

**Questions that usually follow.**
- *Why growing delays?* Retrying quickly adds load to a system that is already struggling.
- *Why 40 seconds in total?* It is longer than the 30 seconds the circuit breaker stays
  open, so the last retry has a real chance.
- *What do you do with a dead letter?* Read the error in its headers, fix the cause, then
  send it to the original topic again. Deduplication makes that safe.

**Study.**
1. [Handling exceptions](https://docs.spring.io/spring-kafka/reference/kafka/annotation-error-handling.html),
   Spring Kafka. Read `DefaultErrorHandler` and the dead-letter part.

**In the code.** `notification-service/.../KafkaConfig`.

---

## 4. Transaction propagation

**The problem.** The row saying "this email failed" was never saved. The failure rolled
back the transaction, and the row went with it.

**The decision.** Write that row in its own transaction with `REQUIRES_NEW`.
`markProcessed` uses `MANDATORY`: it fails if no transaction is open, because recording an
event outside the work's transaction would be wrong.

**What it costs.** For a moment, one thread uses two database connections. With a small
connection pool and many threads, that can block the application.

I saw it happen while testing topic 13: 10 threads used `REQUIRES_NEW` at the same moment.
Each held one connection and waited for a second, but the pool had only 10. All of them
blocked until the timeout. The audit is safe today because only a few consumer threads use
it.

**Explain it in 30 seconds.**
> By default, a method joins the transaction that is already open. That is right for
> business data, but wrong for an audit log: the record of a failure has to survive the
> rollback caused by that failure. So the audit runs in its own transaction.

**Questions that usually follow.**
- *Why is the audit in a separate class?* Spring applies `@Transactional` through a proxy
  around the object. A call from one method to another in the same class skips the proxy,
  so the annotation would be ignored.
- *Which exceptions cause a rollback?* By default, unchecked exceptions and errors, not
  checked exceptions.

**Study.**
1. [Transaction propagation](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/tx-propagation.html), Spring.

**In the code.** `NotificationAudit`, `ProcessedEvents`.

---

## 5. Circuit breaker, and when not to use a fallback

**The problem.** The circuit breaker was in the project but never enabled. If it had been,
its fallback would have saved "0 spent" as if it were real.

**The decision.** Enable it, with no fallback. A refresh returns 503. Reading a budget still
works, with the last known value.

**Why not return a default?** It suits suggestions or an avatar. For money, a wrong number
is worse than an error.

**What it costs.** During an outage, you can't create a budget, because its starting total
can't be calculated.

**Explain it in 30 seconds.**
> If a service I depend on is down, calling it again and again wastes my threads and slows
> its recovery. After enough failures, the circuit opens and calls fail immediately. After
> 30 seconds, two trial calls decide whether to close it. I chose not to have a fallback,
> because an invented amount of money is worse than a clear error.

**Questions that usually follow.**
- *What are the states?* Closed (normal), open (fail at once), half-open (a few trials).
- *How is it different from a timeout?* A timeout limits one call. A circuit breaker
  remembers past calls and stops making new ones. You need both.
- *And from a retry?* A retry is for a short glitch, a circuit breaker for a longer outage.

**Study.**
1. Video: [Circuit Breaker Pattern](https://www.youtube.com/watch?v=ADHcBxEXvFA), Defog Tech.
2. [CircuitBreaker](https://martinfowler.com/bliki/CircuitBreaker.html), Martin Fowler.
3. [Circuit breaker support](https://docs.spring.io/spring-cloud-openfeign/reference/spring-cloud-openfeign.html), Spring Cloud OpenFeign.

**In the code.** `budget-service/src/main/resources/application.yml`, `TransactionClient`.

---

## 6. Race conditions and atomic operations

**The problem.** One refresh token, sent 12 times at the same moment, worked 7 times. The
code read the token, then deleted it, and other requests got in between.

**The decision.** Do both in one operation that can't be interrupted.

| Case | Before | Now |
|---|---|---|
| Refresh token | `GET`, then `DEL` | `GETDEL` |
| Unique email or budget | `exists`, then `save` | `UNIQUE` constraint, mapped to 409 |
| Duplicate event | `SELECT`, then `INSERT` | `INSERT ... ON CONFLICT` |
| Two recalculations of one budget | read, then write | row lock (`PESSIMISTIC_WRITE`) |

**Why not `synchronized`?** It only works inside one JVM. With two instances of the
service, the race comes back. The database or Redis must decide.

**Explain it in 30 seconds.**
> "Check, then act" is not safe when requests run at the same time, because another request
> can act between the two steps. I moved the decision to the one place all instances share:
> a unique constraint in PostgreSQL, or an atomic command in Redis.

**Questions that usually follow.**
- *Why keep `existsByEmail` if the constraint decides?* It gives a quick answer without
  hashing the password. The constraint is what makes it correct.
- *Optimistic or pessimistic locking?* Optimistic uses a version column and fails if someone
  else changed the row, which suits rare conflicts. Here every event for a budget touches
  the same row, so waiting is simpler than failing and retrying.
- *Why `ORDER BY id` in the locking query?* Two transactions that lock the same rows in a
  different order can wait for each other forever. That is a deadlock.

**Study.**
1. [GETDEL](https://redis.io/docs/latest/commands/getdel/), Redis (one page).
2. [Explicit locking](https://www.postgresql.org/docs/current/explicit-locking.html), PostgreSQL. Read the row-level lock and deadlock parts.

**In the code.** `TokenService.consumeRefreshToken`, `AuthService.register`,
`BudgetRepository`.

---

## 7. Access tokens and refresh tokens

**The problem.** The API said a token lasted 15 minutes. It really lasted 24 hours.

**The decision.** Access tokens last 15 minutes, and the number in the response comes from
the configuration, so the two can't disagree. A refresh token works once.

**What it costs.** The client makes one refresh call every 15 minutes.

**Explain it in 30 seconds.**
> The gateway checks a JWT with only its signature, without asking anyone. That is fast, but
> it means I can't cancel one. So it lives for 15 minutes. The refresh token lives longer,
> but it is stored in Redis, so I can revoke it, and it is replaced each time it is used.

**Questions that usually follow.**
- *How would you log someone out at once?* Keep a blocklist of token IDs in Redis until
  they expire. That adds a lookup to every request.
- *What if a refresh token is stolen?* If the thief uses it first, the real user's refresh
  fails. A stronger design treats a second use as theft and cancels all of that user's
  tokens. FinSight doesn't do that yet.

**Study.**
1. [What are refresh tokens](https://auth0.com/blog/refresh-tokens-what-are-they-and-when-to-use-them/), Auth0. Focus on rotation and reuse detection.

**In the code.** `auth-service/.../TokenService`, `AuthService.refresh`.

---

## 8. The gateway as a trust boundary

**The problem.** Services trust the `X-User-Id` header, and their ports were open. Anyone
could call `account-service` directly and act as any user.

**The decision.** Only the gateway has a public port. It deletes identity headers sent by
clients, then sets them from the verified token. Login and AI chat are rate limited.

**What it costs.** Inside the network, services still trust each other completely. The next
step is for each service to check the token itself.

**Explain it in 30 seconds.**
> Authentication happens once, at the gateway. It removes any identity header the client
> sent, checks the JWT, and sets the header itself. The weak point is that services trust
> the network, so one hacked container could act as any user. The fix I plan is for each
> service to validate the token: defense in depth.

**Questions that usually follow.**
- *How does the rate limiter work?* A token bucket in Redis: 10 tokens, one added per
  second. Each request takes one, and an empty bucket gives 429.
- *Why Redis and not memory?* With two gateways, each would keep its own count.
- *What if Redis is down?* Requests are let through. For login, that favors staying
  available over being strict.

**Study.**
1. [RequestRateLimiter](https://docs.spring.io/spring-cloud-gateway/reference/spring-cloud-gateway-server-webflux/gatewayfilter-factories/requestratelimiter-factory.html), Spring Cloud Gateway.

**In the code.** `api-gateway/.../JwtAuthenticationFilter`, `docker-compose.yml`.

---

## 9. Date ranges

**The problem.** A transaction in the last minute of a period was not counted. The range
ended at `23:59:59`, and Feign's default date format dropped the seconds.

**The decision.** A period includes its start and excludes its end:
`start <= date < day after the end`. Dates travel in ISO format.

**Explain it in 30 seconds.**
> I use half-open ranges. There is no "last moment of the day" to get wrong, and periods
> that follow each other never overlap or leave a gap.

**In the code.** `TransactionRepository`, `TransactionClient`.

---

## 10. What to test in a microservice, and with what

**The problem.** The project had 17 automated tests, all about the format of error
messages. Every bug above passed them.

**The decision.** Most tests start one whole service with its real PostgreSQL, Kafka or
Redis in Docker, through Testcontainers. The other services are replaced by a stub.

**Why not unit tests with mocks?** The bugs were not in the Java logic. They were in an SQL
query, a Redis command, a transaction, a date format and a configuration file. A mock of
the repository would have returned whatever I told it to, and the test would have passed.

**Why not H2, an in-memory database?** H2 is not PostgreSQL. This project uses enum types,
`JSONB`, `ON CONFLICT` and `pgvector`, and the tests should use what production uses.

**What it costs.** Docker must be running, and a service takes about a minute to start for
its tests. To limit that, all tests of one service share the same containers.

**Explain it in 30 seconds.**
> In a microservice, most of the risk is where the code meets the database, the broker and
> other services, so that is where I put most of my tests. Testcontainers starts the same
> image versions as my Docker Compose file. I stub the other services over real HTTP, so
> timeouts, date formats and the circuit breaker are tested too.

**Questions that usually follow.**
- *Isn't that against the test pyramid?* The pyramid suits a large application with a lot of
  logic. Small services with little logic often use the "honeycomb": few unit tests, many
  integration tests, few end-to-end tests.
- *How do tests stay independent if they share a database?* Each test creates its own random
  user, so it never sees another test's data. Nothing needs to be cleaned.
- *What is missing?* A check of the HTTP calls between services. For events, see topic 21.
- *Why an annotation, `@IntegrationTest`?* Spring reuses a started application when the test
  configuration is identical. One annotation keeps it identical.

**Study.**
1. Video: [Spring Boot Testcontainers](https://www.youtube.com/watch?v=erp-7MCK5BU), Dan Vega. Start here.
2. [Testcontainers in Spring Boot](https://docs.spring.io/spring-boot/reference/testing/testcontainers.html). Focus on `@ServiceConnection`.
3. [Testing of Microservices](https://engineering.atspotify.com/2018/01/testing-of-microservices), Spotify. The honeycomb.
4. [The Practical Test Pyramid](https://martinfowler.com/articles/practical-test-pyramid.html). Long, read the first half.
5. [Context caching](https://docs.spring.io/spring-framework/reference/testing/testcontext-framework/ctx-management/caching.html), Spring.

**In the code.** `support/IntegrationTest.java` in each service, then
`SpendingSummaryTest` (the easiest one) and `BudgetUpdateTest`.

---

## 11. Testing Kafka and simultaneous requests

**The problem.** After an event is published, the result arrives later. And a race condition
only shows when requests really overlap.

**The decision.**
- For events, Awaitility checks again and again until the result is right, or fails after
  15 seconds. There is no `Thread.sleep` to guess how long it takes.
- For races, a `CyclicBarrier` holds all threads and releases them at the same moment.
- For the row lock, the stub answers the first request slowly. The second one would
  overtake it without the lock, so the order is controlled and not left to luck.

**Why not `Thread.sleep(5000)`?** Too short on a slow machine, and the test fails for no
reason. Too long everywhere else, and every run wastes time.

**Explain it in 30 seconds.**
> I test asynchronous code by waiting for a result, not for a duration. To check that
> something does *not* happen, like a second email, I publish one more event on the same
> partition. Kafka keeps the order, so when the last event is done, the earlier ones are too.

**Questions that usually follow.**
- *What is a flaky test?* One that sometimes fails with the same code. People stop trusting
  it, then stop trusting all the tests.
- *Can a race test pass by luck?* Yes. It can miss a race, but it can't invent one. That is
  why the row lock test controls the order.

**Study.**
1. [Eradicating Non-Determinism in Tests](https://martinfowler.com/articles/nonDeterminism.html), Martin Fowler. Read "Asynchronous Behavior".
2. [Awaitility usage](https://github.com/awaitility/awaitility/wiki/Usage), for reference.

**In the code.** `AuthFlowTest.simultaneously`,
`BudgetUpdateTest.slowRecalculationCannotOverwriteANewerTotal`,
`NotificationTest.sameEventTwice_sendsOneEmail`.

---

## 12. Proving that a test can fail

**The problem.** A new test that is green proves little: it may be checking nothing.

**The decision.** After writing the tests, I put the old bugs back in a copy of the project
and checked that the right test turned red.

**What it found.** Git ignores `local-overrides.yml`, so the copy didn't contain it. Two
services broke, for reasons that had nothing to do with the bugs I put back:

- `transaction-service` didn't start. `application.yml` had a setting that referred to
  itself: `bootstrap-servers: ${spring.kafka.bootstrap-servers:...}`.
- `ai-service` wrote embeddings to a table that doesn't exist. The right table name was only
  in my local file, so in Docker, indexing for the AI search failed every time.

**The lesson.** A local file that Git ignores should hold secrets and addresses, nothing else.
Anything the code needs to be correct belongs in the committed configuration.

**Explain it in 30 seconds.**
> I don't trust a test until I have seen it fail, so I put each bug back in a clean copy and
> check that a test catches it. The clean copy also showed that two services only worked on
> my machine, thanks to a file that Git ignores. Now CI runs every test from a fresh clone, so
> that kind of bug can't stay hidden.

**Questions that usually follow.**
- *Isn't code coverage enough?* Coverage says a line ran, not that anyone checked its
  result. A test with no assertion can give 100%.
- *Can this be automated?* Yes, with PIT. It changes the code in small ways and reports the
  changes that no test noticed.

**Study.**
1. [PIT](https://pitest.org/), the introduction page.

---

## 13. Account balances: adding once, and lost updates

**The problem.** The balance of every account stayed at 0. Nothing told `account-service`
that a transaction existed.

**The decision.** `account-service` listens to `transaction.created` and adds the amount to
the balance: plus for an income, minus for an expense. In one database transaction, it
stores the event ID and changes the balance. Both are saved, or neither is.

**Why add here, when budgets replace the total?** This is the best question to prepare,
because both choices are right.

| | Budget | Balance |
|---|---|---|
| Covers | one month, one category | the whole history |
| Cost of recalculating | small | grows with every transaction |
| Safe with duplicates because | the same total replaces itself | each event ID is stored |
| Repairs itself after an error | yes | no |

**Why not read the balance, add in Java, then save?** Two transactions can both read 100. One
writes 110, the other writes 105, and the first 10 is lost. This is a *lost update*.
`UPDATE accounts SET balance = balance + 10` is one statement: PostgreSQL locks the row, and
the second update starts from the result of the first.

**Why not call `account-service` over HTTP when a transaction is created?** The two services
have two databases, so one database transaction can't cover both. If the service stopped
between the two, the transaction would exist without changing the balance.

**What it costs.**
- The balance is a few seconds late. That is why it can't be used to refuse an expense.
- It can become negative. The expense already happened, so refusing the event would only
  make the balance wrong.
- A wrong amount stays wrong. Real banks compare balances with the list of transactions
  every day (reconciliation). FinSight doesn't do that yet.

**Explain it in 30 seconds.**
> The balance is a projection: account-service builds it from the events of
> transaction-service. I add each amount with one atomic UPDATE, so simultaneous
> transactions can't overwrite each other. I store the event ID in the same database
> transaction, so a repeated event isn't counted twice. The price is that the balance is a
> few seconds late.

**Questions that usually follow.**
- *Does the order of events matter?* No. 10 + 5 and 5 + 10 give the same balance, so events of
  one account can be handled in any order.
- *What if the service stops after updating the balance, before telling Kafka?* Kafka
  delivers the event again. Its ID is already stored, so it is skipped.
- *What if the account doesn't exist?* The event goes straight to the dead-letter topic, and
  its ID is not stored, so it can be sent again after a repair.
- *What about transactions made before this feature?* They count only if Kafka still has
  them. Otherwise a one-time script must add them.

**Study.**
1. [Database per service](https://microservices.io/patterns/data/database-per-service.html). Why one transaction can't cover two services.
2. [Locking and the lost update](https://vladmihalcea.com/a-beginners-guide-to-database-locking-and-the-lost-update-phenomena/), Vlad Mihalcea. The diagrams at the start are enough.
3. [Transaction isolation](https://www.postgresql.org/docs/current/transaction-iso.html), PostgreSQL. Read "Read Committed" only.

**In the code.** `BalanceService.apply`, `AccountRepository.addToBalance`, then
`AccountBalanceTest`.

---

## 14. Transfers: when a saga is not needed, and deadlocks

**The problem.** A transfer changes two balances. If only one changes, money disappears or
appears from nowhere.

**The decision.** One database transaction locks both accounts, checks them, changes both
balances and saves the transfer. If anything fails, nothing is saved.

**Why not a saga?** A saga replaces a database transaction when the data is in several
databases. Here both accounts are in `account-db`, so a normal transaction works, and it is
simpler and safer. With a saga, there would be a moment when the money has left one account
and not reached the other.

**Why lock in ID order?** Imagine two transfers at the same moment, A to B and B to A:

| Without a fixed order | With ID order |
|---|---|
| Transfer 1 locks A | Transfer 1 locks A |
| Transfer 2 locks B | Transfer 2 wants A, so it waits |
| Transfer 1 wants B and waits | Transfer 1 locks B, finishes, releases both |
| Transfer 2 wants A and waits: **deadlock** | Transfer 2 continues |

PostgreSQL notices a deadlock after one second and cancels one of the two, which the user
sees as an error.

**Why check the balance after locking?** Before the lock, 8 simultaneous transfers of 30 can
all read a balance of 100 and all decide there is enough. After it, each one sees the result
of the previous one, so 3 pass and 5 are refused.

**What it costs.** Transfers that use the same account wait for each other. The balance may
also be a few seconds late (topic 13), so an expense on its way can still bring it below zero.

**Explain it in 30 seconds.**
> Both accounts belong to the same service, so I used one local transaction. A saga would add
> intermediate states and compensation for a problem I don't have. I lock both rows in ID
> order to avoid deadlocks, and I check the balance after locking, so two transfers can't
> spend the same money.

**Questions that usually follow.**
- *When would you need a saga?* When one step is in another database or another company. A
  payment to an external bank is a good example: I can't include it in my transaction.
- *Why pessimistic locking here?* Two transfers on one account are a real conflict, and
  waiting a few milliseconds is better than failing and asking the client to retry.
- *Why is there a `CHECK (amount > 0)` in the database when Java already checks it?* The
  database is the last barrier. It also protects against a script or a future bug.

**Study.**
1. [Explicit locking](https://www.postgresql.org/docs/current/explicit-locking.html), PostgreSQL. Read "Deadlocks" again.
2. [Saga](https://microservices.io/patterns/data/saga.html). Read it now, to see why this case doesn't need it.

**In the code.** `TransferService.transfer`, `AccountRepository.findAllForUpdate`, then
`TransferTest.oppositeTransfers_doNotBlockEachOther`.

---

## 15. Idempotency keys: a retry must not move money twice

**The problem.** The user sends a transfer, the server does it, and the network cuts before
the answer arrives. The application retries, and the money moves twice.

**The decision.** The client creates a UUID for each transfer and sends it in the
`Idempotency-Key` header. A retry uses the same key. The server stores the key with the
transfer. If the key is already there, it returns the first transfer and moves nothing.

**Why must the client create the key?** Only the client knows whether this is a retry or a
second transfer of the same amount. For the server, the two requests look identical.

**Three details that matter.**
- The key is looked up *after* locking the accounts. Two copies arriving together would
  otherwise both find nothing.
- The same key with another amount is refused with 409. It is a bug in the client, and
  returning the old transfer would hide it.
- A refused transfer doesn't use up its key, so the client can retry with the same key once
  there is enough money.

**What it costs.** Every client must create and keep a key. The keys are stored with the
transfers and are never deleted.

**Explain it in 30 seconds.**
> POST is not idempotent, and networks fail. So the client sends a unique key with each
> transfer, and I store it with a unique constraint. A retry returns the first result. It is
> the same idea as the event ID in my Kafka consumers: at-least-once delivery, plus
> deduplication.

**Questions that usually follow.**
- *Which HTTP methods are already idempotent?* GET, PUT and DELETE: repeating them leaves the
  same state. POST is not.
- *How does Stripe do it?* The same way, with the same header. It keeps keys for at least 24
  hours.

**Study.**
1. [Designing robust APIs with idempotency](https://stripe.com/blog/idempotency), Stripe. Short, and the best text on this topic.
2. [Idempotent requests](https://docs.stripe.com/api/idempotent_requests), Stripe API reference.

**In the code.** `TransferController`, `TransferService.replay`,
`V3__create_transfers_table.sql`.

---

## 16. The payment saga: undoing a step instead of rolling back

**The problem.** Paying someone at another bank changes two databases: ours and the bank's. We
can't put both in one transaction.

**The decision.** A saga: several small transactions, and a way to undo the first one.

| Step | What happens | Payment status |
|---|---|---|
| 1 | One transaction takes the money and saves the payment | `PENDING` |
| 2 | The bank is called, with no transaction open | `PENDING` |
| 3a | The bank accepts | `COMPLETED` |
| 3b | The bank refuses: one transaction gives the money back | `REFUNDED` |

Step 3b is the *compensation*. It isn't a rollback: step 1 is already committed and visible, so
we add a second movement that cancels it.

**Why a table and a job, not a direct call?** If the service crashes after taking the money, the
row is still `PENDING`, and the job picks it up after the restart. The `payments` table is the
to-do list. It plays the same role as the outbox in topic 1.

**Why no transaction during the bank call?** A transaction keeps a database connection. With 10
connections and a bank that takes 3 seconds, 10 payments would block every other request.

**What if two instances run?** `FOR UPDATE SKIP LOCKED` gives each one a different payment. The
date of the next attempt is saved *before* the call, so the others leave that payment alone.

**What it costs.** The user gets "pending" instead of a final answer. For a moment the money is
gone and nobody has received it yet: a saga has no isolation.

**Explain it in 30 seconds.**
> The bank can't join my database transaction, so I used an orchestrated saga. First I debit the
> account and save the payment as pending, in one transaction. A job calls the bank outside any
> transaction. If the bank refuses, I compensate by crediting the account. The state is in a
> table, so a crash at any point only delays the payment.

**Questions that usually follow.**
- *Orchestration or choreography?* Orchestration: one component knows all the steps. With
  choreography, each service reacts to events. It couples services less, but nobody has the
  full picture.
- *How do you avoid refunding twice?* The update says `WHERE status = 'PENDING'`. The second one
  changes 0 rows, so it gives nothing back.
- *Why not a `payment-service`?* The debit and the payment would be in two databases, so even
  the first step would become distributed.
- *What if the refund fails?* The status and the refund are in the same transaction, so the
  payment stays `PENDING` and is tried again.

**Study.**
1. [Saga](https://microservices.io/patterns/data/saga.html), microservices.io.
2. Video: [Saga Pattern Explained: Orchestration vs Choreography](https://www.youtube.com/watch?v=TJMkz4sZRdQ).
3. [Compensating Transaction](https://learn.microsoft.com/en-us/azure/architecture/patterns/compensating-transaction), Microsoft.
4. [SELECT, "The Locking Clause"](https://www.postgresql.org/docs/current/sql-select.html), PostgreSQL. Look for `SKIP LOCKED`.

**In the code.** `PaymentProcessor` (15 lines, start there), then `PaymentService`: `create`,
`claimNext`, `settle`.

---

## 17. Timeouts: "I don't know" is not "it failed"

**The problem.** We send a payment and get no answer in 3 seconds. Did the bank pay? There are
two possibilities, and from our side they look the same:

- the request never arrived, so nothing was paid;
- the bank paid, and the answer was lost.

If we refund in the second case, the recipient has the money and so does the user.

**The decision.** Only an answer that says `ACCEPTED` or `REFUSED` counts. For a timeout, a 500, a
503 or an answer we can't read, we send the *same* payment again with the *same* key. A bank
that already paid returns its first answer.

**Why wait longer after each attempt?** The delay goes from 10 seconds to 10 minutes, doubling
each time (exponential backoff). A bank in trouble doesn't recover faster under more requests.

**Why does the call need a timeout at all?** Without one, a bank that never answers blocks the job
forever, and no payment goes out any more.

**What it costs.** It only works if the other side accepts an idempotency key. If it doesn't, you
need a way to ask "did you do payment X?" before you send it again.

**Explain it in 30 seconds.**
> A timeout doesn't tell me whether the payment happened. So I never compensate on a timeout,
> only on an explicit refusal. I retry with the same idempotency key and exponential backoff,
> until the bank gives a decision.

**Questions that usually follow.**
- *What if the bank never answers?* The payment stays pending. After some time a person has to
  look at it. The alert is not built yet.
- *What is jitter?* A random part added to the delay, so that many clients don't all retry at the
  same moment. There is only one client here, so it isn't needed yet.
- *Would a circuit breaker help?* Yes, during a long outage: it stops calls that will fail anyway.
  It doesn't replace the retries. See topic 23.

**Study.**
1. [Timeouts, retries, and backoff with jitter](https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/), AWS. The best text on this topic.
2. Read [topic 15](#15-idempotency-keys-a-retry-must-not-move-money-twice) again: here we are the client who sends the key.

**In the code.** `BankClient.pay`, then `PaymentTest.neverRefundsWithoutADecisionFromTheBank`.
To see it live, pay an IBAN that ends with `0003` (see the README).

---

## 18. A crash test, and a bug in another service

**The problem.** I killed `account-service` to test the payment saga. The saga was fine, but every
request through the gateway failed for 10 minutes.

**How the cause was found.** Compare what each part believes:

| Who | Address of `account-service` |
|---|---|
| Docker (the truth) | `172.22.0.13` |
| Eureka | `172.22.0.13` |
| The gateway's error log | `172.22.0.10`, which now belongs to `bank-simulator` |

So Eureka was right and the gateway was wrong. The gateway receives a *name* from Eureka and asks
Docker's DNS for the address. The DNS answer said "valid for 600 seconds", which is exactly how
long the failure lasted.

**The decision.** The gateway keeps an address for 5 seconds at most.

**Why is this dangerous, and not only slow?** Addresses are reused. The requests, with the user's
identity headers, went to another service.

**Explain it in 30 seconds.**
> I killed a service on purpose to test my saga. The saga recovered, but the gateway kept calling
> the old IP. Eureka had the right data, so I looked at the DNS answer: its TTL was 600 seconds,
> the exact length of the outage. I limited the DNS cache to 5 seconds and repeated the same
> crash: it now recovers immediately.

**Questions that usually follow.**
- *What is a TTL?* The time during which a DNS answer can be reused without asking again.
- *Do the other services have this problem?* Less. Java's own DNS cache keeps an address for 30
  seconds, and the gateway doesn't use it: Netty has its own.
- *And in Kubernetes?* A Service has a stable address that doesn't change when a pod restarts, so
  the problem mostly disappears.

**Study.**
1. [Reactor Netty reference, "Host Name Resolution"](https://projectreactor.io/docs/netty/release/reference/http-client.html).
2. [Service discovery](https://microservices.io/patterns/client-side-discovery.html), microservices.io.

**In the code.** `HttpClientConfig` in `api-gateway`. It is 3 lines: finding them was the work.

---

## 19. Two relays, and a Kafka that doesn't answer

**The problem.** The outbox (topic 1) had two weaknesses:

- With two instances of a service, both read the same rows and sent every event twice.
- With Kafka down, the relay waited up to 2 minutes *per event*, for 100 events, with a database
  transaction open.

**The decision.**
- `FOR UPDATE` locks the rows that a relay reads. `SKIP LOCKED` tells the other relay to take the
  next rows, not to wait.
- The Kafka timeouts are now 5 to 10 seconds, and the relay stops after the first timeout. If Kafka
  doesn't answer for one event, it won't answer for the next 99.

**Why not stop after every error?** An event can be too big for Kafka. It fails each time, and it
would block all the others for ever. So the relay asks *why* it failed: "Kafka is not there" stops
the batch, "this event is wrong" doesn't.

**What it costs.** Two relays don't keep the order between events. This is fine here, because
additions and recalculations give the same result in any order.

**Explain it in 30 seconds.**
> My relay reads the outbox with FOR UPDATE SKIP LOCKED, so I can run several instances without
> sending events twice. It also fails fast: one timeout stops the batch, because holding a
> database transaction open while a broker is down turns one outage into two.

**Questions that usually follow.**
- *Is it exactly-once now?* No. If the relay crashes after sending and before its commit, the event
  is sent again. It is at-least-once, with consumers that remove duplicates.
- *What if you need the order?* Run one relay at a time, with a lock, and use the same Kafka key for
  the events that must stay in order.
- *Why delete old events after 7 days?* The table would grow for ever. 7 days leave time to
  investigate.

**Study.**
1. [Transactional outbox](https://microservices.io/patterns/data/transactional-outbox.html), microservices.io.
2. [Outbox Event Router](https://debezium.io/documentation/reference/stable/transformations/outbox-event-router.html),
   Debezium. The alternative without a relay: interviewers like this question.

**In the code.** `OutboxRelayService`, then `OutboxRelayServiceTest` (2 short tests) and
`OutboxRelayTest`.

---

## 20. Dead letters: notice, fix, replay

**The problem.** A dead-letter topic is useless if nobody looks at it. The event isn't lost, but the
balance is still wrong.

**The decision.** Three steps:

1. **Notice.** Each consumer increments a counter, `kafka_dead_letters_total`. Prometheus raises an
   alert when it grows.
2. **Fix.** The log gives the topic, the key and the error.
3. **Replay.** `scripts/replay-dead-letters.sh transaction.created` sends the events back.

**Why is a replay safe?** All the consumers receive the event again, even those that handled it the
first time. They find its ID in `processed_events` and skip it. The consumer that failed doesn't
have the ID, because its transaction was rolled back (topic 4).

**A detail that surprises people.** Prometheus calculates an increase between two values. If the
counter appears for the first time with the value 1, there is no increase to see, and no alert. So
the counter is created at startup, with 0.

**What it costs.** A person must act. And `processed_events` must be kept, or a late replay would
count the money twice.

**Explain it in 30 seconds.**
> Dead letters are counted, and an alert fires when the counter increases. After fixing the cause, I
> replay them with a script. It is safe because every consumer is idempotent.

**Questions that usually follow.**
- *Why not replay automatically?* The event already failed 5 times. Without a fix, it would go
  round in circles.
- *What do you alert on besides dead letters?* Consumer lag: how many events are waiting. It isn't
  measured here yet.

**Study.**
1. [Dead letter queue](https://www.confluent.io/learn/kafka-dead-letter-queue/), Confluent.
2. [Alerting rules](https://prometheus.io/docs/prometheus/latest/configuration/alerting_rules/), Prometheus.

**In the code.** `KafkaConfig` in `account-service`, `infrastructure/prometheus/alerts.yml`, and the
script.

---

## 21. Contracts between services

**The problem.** `transaction-service` renames `amount` to `value`. Its tests pass. The tests of
`account-service` pass too, because they use an event written by hand, with the old name. Everything
is green, and balances stop moving in production.

**The decision.** One example per event, in `contracts/`, used on both sides:

| Side | What its test does |
|---|---|
| Sender | creates a real event and compares it with the example |
| Receivers | receive the example and check the result: a balance, an email |

The sender may *add* fields. It can't remove or rename one without breaking its own test.

**Why not test all the services together?** It would find this bug, but it is slow, fragile, and
doesn't say who is wrong. A contract test is as fast as a normal test.

**Why not share the Java class?** Then all the services depend on the same library, and must be
updated together. That is a "distributed monolith": the costs of microservices without the freedom.

**What it costs.** An example isn't a full schema: it doesn't say which fields can be empty.

**Explain it in 30 seconds.**
> Each event has one example file. The producer's test checks that it still sends that, and the
> consumers' tests use it as input. If someone renames a field, a test fails before the merge. With
> separate repositories I would use Pact or a schema registry.

**Questions that usually follow.**
- *How do you rename a field, then?* In three steps: add the new field, move the consumers to it,
  then remove the old one.
- *What is a backward compatible change?* One that old consumers survive, such as a new field. It
  works because they ignore fields they don't know.

**Study.**
1. [Contract test](https://martinfowler.com/bliki/ContractTest.html), Martin Fowler. Two minutes.
2. [Consumer-driven contracts](https://martinfowler.com/articles/consumerDrivenContracts.html). Longer,
   for when you want the full idea.

**In the code.** `contracts/transaction.created.json`, then `Contracts` in `budget-service`, which is on
both sides.

---

## 22. A slow service must not take your database connections

**The problem.** To save a transaction, `transaction-service` first asks `account-service` whether the
account is active. The whole method was `@Transactional`:

1. Spring takes a database connection from the pool, which has 10.
2. The code calls `account-service` and waits.
3. Only then does it use the connection.

If `account-service` becomes slow, 10 waiting requests hold all 10 connections. Request 11 only wants to
*read* transactions, and it fails too. One slow service has stopped another: a **cascading failure**.

**The decision.** Call first, with no transaction. Then open a short one for the two writes, with
`TransactionTemplate`. The chat had the same problem, with a model that can take 30 seconds.

**Measured.** Real containers, `account-service` frozen, 15 users saving at the same time:

| | Before | After |
|---|---|---|
| Another user *reads* transactions | error 500 after 27.7 s | OK in 0.05 s |
| The 15 saves | error after 55 s or more | error in less than 3 s |
| The next save | error after 55 s | error in 0.01 s, circuit open |

**Why `TransactionTemplate` and not `@Transactional` on a second method?** Spring adds the transaction
from outside the object. When a method calls another method of the same class, the annotation is
ignored, without any error. This is a favourite interview question.

**What it costs.** The account can be closed between the check and the save. That was already possible
before: my transaction never locked anything in the other service's database.

**A bug found on the way.** The chat saved the question and the answer in one transaction. In
PostgreSQL, `NOW()` is the time when the *transaction* started, so both had the same time, and the
history could come back in the wrong order.

**Explain it in 30 seconds.**
> I had an HTTP call inside a database transaction. When the other service was slow, each request kept
> a connection while it waited, so the pool ran out and even simple reads failed. I moved the call
> before the transaction and added timeouts. My test checks that no connection is in use during the
> wait.

**Questions that usually follow.**
- *Why not a bigger pool?* It only delays the problem, and each connection costs memory in PostgreSQL.
- *How would you see it in production?* `hikaricp_connections_active` at the maximum and
  `hikaricp_connections_pending` above 0, while the database itself is calm.
- *When may you keep the call inside?* When you need a lock during the call, as in `budget-service`.
  Then the timeout must be short.

**Study.**
1. [About pool sizing](https://github.com/brettwooldridge/HikariCP/wiki/About-Pool-Sizing), HikariCP. Why a small
   pool is often faster.
2. [Using @Transactional](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html),
   Spring. Look for "self-invocation".

**In the code.** `createTransaction` in `TransactionService`, then `AccountServiceOutageTest`.

---

## 23. What must not open a circuit

Read [topic 5](#5-circuit-breaker-and-when-not-to-use-a-fallback) first.

**The problem.** A circuit breaker counts exceptions, and with Feign a 404 is an exception. A user who
sends 5 unknown account IDs would open the circuit, and nobody could save a transaction for 30 seconds.
The protection would become the attack.

**The decision.** Only signs that the *service* is in trouble count: a timeout, no connection, a 5xx.
A 4xx says "your request is wrong", so the service works.

**The same tool, three different reactions.** This is the part to remember:

| Call | When the circuit is open | Why |
|---|---|---|
| `transaction-service` → `account-service` | error 503 | without the check, nothing may be saved |
| `account-service` → bank | payments wait in the table | nobody is waiting for the answer |
| chat → Hugging Face | the chat answers without the search | the search only improves the answer |

**A detail in the payments.** Each attempt doubles the delay before the next one. If payments were
claimed while the circuit is open, they would use their attempts for nothing, and wait up to 10 minutes
after the bank is back. So the job looks at the circuit *before* it takes a payment.

**A surprise in the tests.** 6 requests arrived as 12. Apache HttpClient, used by the test, silently
sends a request again after a 503, even a POST. It is one more reason for idempotency keys: the client
may retry without telling you.

**A second surprise.** The test for Hugging Face counted too many calls. Spring AI didn't know the size of
the vectors, so it called the model with a dummy text before every search, only to measure the answer.
One line, `dimensions: 768`, removed half of the calls. Count the calls in your tests, not only the results.

**Explain it in 30 seconds.**
> A circuit breaker needs two choices: what counts as a failure, and what to do when it is open. I
> ignore 4xx, or a single user could block everyone. And I react differently for each call: an error
> for a mandatory check, a queue for payments, and a simpler answer for an optional feature.

**Questions that usually follow.**
- *Why no automatic retry between services?* Retries multiply. If 3 services in a row try 3 times, the
  last one receives 27 calls when it is already in trouble. I retry only in the background, with a
  growing delay.
- *Two instances: do they share the circuit?* No. Each one learns alone. It is simpler, and one instance
  with a network problem doesn't stop the others.
- *What is a bulkhead?* A limit on the number of calls at the same time to one service. I don't have
  one: the timeouts and the circuit already limit the wait.

**Study.**
1. [CircuitBreaker](https://resilience4j.readme.io/docs/circuitbreaker), Resilience4j. Read the table of settings.
2. [Addressing cascading failures](https://sre.google/sre-book/addressing-cascading-failures/), Google SRE book.
   Long, but the part on retries is worth it.

**In the code.** The `resilience4j` section of the three `application.yml` files, `BankClient.isAvailable`, and
`PaymentProcessor`.
