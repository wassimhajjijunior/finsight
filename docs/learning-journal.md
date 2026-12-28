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

Study order: 1, 2, 5, 4, then the rest. The first four come up most in microservices
interviews.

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
- *What happens with two instances of the service?* Both could read the same rows and send
  them twice. This isn't solved yet. The usual fix is `SELECT ... FOR UPDATE SKIP LOCKED`.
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

**What it costs.** One failing event holds up its partition for 40 seconds. Nobody watches
the dead-letter topics yet.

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
