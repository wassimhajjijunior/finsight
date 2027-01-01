# Design decisions

Each entry gives the problem, the choice, the alternative that was rejected, and the
price of the choice.

## 1. Budgets recalculate from the source instead of adding amounts

**Problem.** Budgets only changed when a client called `/refresh`.

**Decision.** `budget-service` consumes `transaction.created`. The event only says that
something changed; the service then asks `transaction-service` for the total and
replaces the stored amount.

**Rejected.** Adding the event's amount to the stored total. It needs no HTTP call, but a
duplicate event, or a refresh that runs before the event arrives, counts money twice.

**Price.** `transaction-service` must be reachable when the event is handled. Retries
cover short outages. The budget row stays locked during the call, so that two
recalculations cannot overwrite each other; timeouts keep the lock short.

## 2. A failed call keeps the last known value

**Problem.** The circuit breaker fallback returned 0, which would have been saved and
shown as "0 spent".

**Decision.** No fallback. A refresh returns 503 when `transaction-service` is down, and
reading a budget still works from the stored value.

**Rejected.** Returning a default. That suits a list of suggestions, not an amount of money.

**Price.** Creating a budget also fails with 503 during an outage, because its starting
amount cannot be computed.

## 3. Consumers deduplicate on the event ID

**Problem.** Consumers used the Kafka key, which identifies the budget. A budget's second
alert looked like a duplicate of the first and was dropped.

**Decision.** Use `eventId` from the payload, recorded with
`INSERT ... ON CONFLICT DO NOTHING` in the same database transaction as the work. The key
stays the aggregate ID, because its job is ordering.

**Rejected.** `SELECT` then `INSERT`. Two consumers can both see "not processed yet".

**Price.** An email can still be sent twice if the service stops between sending it and
committing. SMTP cannot take part in the database transaction.

## 4. Retry with backoff, then a dead-letter topic

**Problem.** A failed event was retried 10 times at once and then dropped.

**Decision.** Retry after 1, 3, 9 and 27 seconds, then move the event to `<topic>-dlt`.
Malformed events go there immediately, since retrying cannot fix them. The 40 seconds in
total outlast the circuit breaker's 30-second open state.

**Rejected.** Non-blocking retry topics (`@RetryableTopic`). They do not hold up other
events, but they lose ordering and add topics.

**Price.** Retries block the partition for up to 40 seconds. Nothing replays or monitors
the dead-letter topics yet (solved by decision 18).

## 5. Failed emails are recorded in their own transaction

**Problem.** The record of a failure was rolled back together with the failure.

**Decision.** The audit row uses `REQUIRES_NEW`, so it survives the rollback.

**Price.** A consumer thread briefly uses two database connections.

## 6. Atomic operations instead of check-then-act

Checking first and acting second leaves a gap in which another request can act.

| Case | Before | Now |
|---|---|---|
| Refresh token | `GET`, then `DEL` | `GETDEL` |
| Duplicate event | `SELECT`, then `INSERT` | `INSERT ... ON CONFLICT` |
| Unique email or budget | `exists`, then `save` | `UNIQUE` constraint, mapped to 409 |

## 7. Access tokens live 15 minutes

An access token cannot be revoked, so its lifetime limits the damage if it is stolen. The
refresh token lives in Redis and can be revoked. The price is one refresh call every 15
minutes.

## 8. Only the gateway is reachable

**Problem.** Services trust `X-User-Id`, and their ports were published. Anyone could send
that header and act as any user.

**Decision.** Compose publishes only the gateway's port. The gateway removes identity
headers sent by clients and does not forward the JWT.

**Price.** This relies on the network alone. Any compromised container can still
impersonate a user. The next step is for each service to validate the token itself.

## 9. Rate limits on login and AI chat

Login is limited to slow down password guessing, chat because each message costs LLM
tokens. The limit is 10 requests at once, then 1 per second, per user or per IP address.

**Price.** Users behind one IP address share a login quota. If Redis is down, Spring Cloud
Gateway lets requests through.

## 10. Time ranges exclude their end

A period is `start <= date < day after the end`. The previous `23:59:59` missed the last
second, and Feign's default date format also dropped the seconds. Dates now travel in ISO
format.

## 11. An account holds one currency

A transaction in another currency is rejected with 400, because adding euros to dollars
gives a meaningless total. Supporting several currencies would need exchange rates stored
with each transaction.

## 12. Tests use real infrastructure

**Problem.** The bugs fixed so far were in SQL, Redis commands, transactions, date formats
and configuration. Tests with mocks would have passed.

**Decision.** Each service is tested as a whole, with the image versions of
`docker-compose.yml` in Testcontainers. Other services are replaced by an HTTP stub.

**Rejected.** An in-memory database such as H2. It has no PostgreSQL enums, `ON CONFLICT` or
`pgvector`, so the tests would check another system than the one that runs.

**Price.** Docker is required, and each service needs about a minute to start its tests.
Services are tested alone, so an event format that breaks a consumer would go unnoticed.

## 13. Balances add each event, budgets replace the total

**Problem.** Account balances stayed at 0 whatever happened.

**Decision.** `account-service` consumes `transaction.created` and adds the amount to the
balance, with one `UPDATE ... SET balance = balance + ?`. The event ID is stored in the same
database transaction, so each event counts once.

**Rejected.**
- Recalculating like budgets do (decision 1). A budget covers one month, a balance covers the
  whole history, so every event would mean summing every transaction ever made.
- `transaction-service` calling `account-service` over HTTP. The two databases cannot share a
  transaction, so a crash between them would leave a transaction without its effect.

**Price.** The balance is a few seconds late, so it cannot be used to refuse an expense, and
it may become negative. An amount that is added cannot repair itself the way a recalculated
total does: a lost or wrong event stays wrong until someone corrects it.

## 14. Transfers between own accounts are one local transaction

**Problem.** Money could not be moved between two accounts.

**Decision.** Both accounts are in `account-db`, so one database transaction updates the two
balances and saves the transfer. The rows are locked in ID order. The client sends an
`Idempotency-Key`, so a repeated request returns the first transfer.

**Rejected.**
- A saga. It exists to coordinate several databases, and here there is only one. It would
  add intermediate states and refunds that a transaction makes unnecessary.
- Locking the source account first, then the destination. Two opposite transfers would each
  hold one lock and wait for the other (a deadlock).

**Price.** Transfers of one account run one after the other. "Insufficient funds" is decided on
a balance that may be a few seconds late (decision 13), so an account can still go below zero
if an expense is on its way.

## 15. A payment to another bank is a saga run by `account-service`

**Problem.** A payment changes our database and the bank's. One transaction cannot cover both.

**Decision.** Three steps, recorded in the `payments` table:

1. One transaction takes the money and saves the payment as `PENDING`. The client gets 202.
2. A job sends the payment to the bank, with the payment ID as the idempotency key.
3. If the bank accepts, the payment becomes `COMPLETED`. If it refuses, one transaction marks
   it `REFUNDED` and gives the money back.

Only an answer that says accepted or refused counts. After a timeout or an error, the
payment stays `PENDING` and the same request is sent again, less and less often.

**Rejected.**
- Refunding after a timeout. The bank may have paid, and then the money exists twice.
- Calling the bank before saving anything. After a crash, nobody would know about the payment.
- Calling the bank inside the transaction. A slow bank would hold database connections until
  none are left, and a rollback would not cancel what the bank did.
- A separate `payment-service`. Taking the money and saving the payment would no longer be one
  transaction, so the first step would need messages and a compensation too.
- Choreography (services reacting to each other's events). There is only one service here, and
  the state of a payment is easier to read in one table.

**Price.** The client must ask for the result. Payments are sent one after the other, so a bank
that times out slows down the others. A payment without a decision stays `PENDING`, and
someone must notice it.

## 16. The gateway remembers an address for 5 seconds only

**Problem.** After a restart, `account-service` had a new address, and the gateway called the old
one for 10 minutes. In the test, `bank-simulator` had received the old address, so it got the
requests of our users.

**Cause.** Eureka gives the gateway a host name, and Docker's DNS says that the address of this
name is valid for 600 seconds. The gateway believed it.

**Decision.** Limit the DNS cache of the gateway's HTTP client to 5 seconds.

**Rejected.** Registering IP addresses in Eureka instead of names. It is common with Docker, but
it changes every service, and the gateway can still use an old copy of the registry for about a
minute.

**Price.** A few more DNS requests, to a server on the same machine.

## 17. Several outbox relays can run, and a relay gives up quickly when Kafka is down

**Problem.** Two instances of a service read the same outbox rows and sent every event twice. When
Kafka was down, the relay waited up to 2 minutes for each of 100 events, with a database
transaction open the whole time.

**Decision.** `SELECT ... FOR UPDATE SKIP LOCKED`: each instance takes rows that the other did
not lock. After a timeout, the relay stops and tries again 5 seconds later. An event that Kafka
refuses for another reason, such as its size, does not block the others. Sent events are deleted
after 7 days.

**Rejected.**
- One relay at a time, with a lock. It keeps the order between events, but no consumer needs that
  order: balances are additions, and budgets are recalculated.
- Debezium. It reads the database log and needs no relay, but it is one more system to run.

**Price.** Two events saved one after the other can arrive in the other order. An event can still
be sent twice after a crash, so consumers keep removing duplicates.

## 18. Dead letters raise an alert and are replayed by hand

**Problem.** An event in a dead-letter topic was safe, but nobody knew that it was there.

**Decision.** Each consumer counts its dead letters. Prometheus raises an alert when the number
grows. `scripts/replay-dead-letters.sh` sends the events back to the original topic.

**Rejected.** Replaying automatically. The event already failed 5 times, and without a fix it
fails again, for ever.

**Price.** The replay reaches every consumer, not only the one that failed. The others skip it as
a duplicate, so `processed_events` must never be emptied.

## 19. Event contracts are example files in the repository

**Problem.** If `transaction-service` renamed a field, its tests and the tests of the consumers
still passed, and the events failed in production.

**Decision.** `contracts/` holds one example per event. The sender's test compares a real event with
the example. The receivers' tests use the example as input. Whoever changes a field breaks a test.

**Rejected.**
- Pact or Spring Cloud Contract. They are made for teams with separate repositories, and need a
  broker or generated code. Here, everything is in one repository.
- A schema registry with Avro. It checks at run time and is the usual choice for many teams, but
  it is one more server.
- Shared Java classes. All services would have to be updated and deployed together.

**Price.** The example shows one case only. The HTTP calls between services have no contract yet.

## 20. No remote call inside a database transaction

**Problem.** `transaction-service` called `account-service` inside its database transaction, and
the chat called the model inside one. Each waiting request kept a database connection. The pool has
10, so 10 slow calls would stop the whole service, even for requests that call nobody.

**Decision.** Call first, then open a short transaction for the writes. Every call has a timeout.

**Rejected.**
- A bigger pool. It only moves the limit, and the database has its own maximum.
- `spring.datasource.connection-fetch: lazy`. It takes the connection at the first query, so it
  works only while nobody adds a query before the call. The code should show the intention.

**Price.** The account can be closed between the check and the save. This was already true: a
transaction in one database does not lock a row in another.

`budget-service` still calls `transaction-service` inside a transaction, because it must keep its
row lock (decision 1). The wait is limited to 3 seconds, and the circuit opens after 5 failures.

## 21. What opens a circuit, and what happens to work that waits

**Problem.** A circuit breaker counts every exception as a failure by default. A 404 is an exception
in Feign, so one user sending 5 unknown account IDs would block the transactions of everyone.

**Decision.**
- A 4xx is ignored: it proves that the other service works.
- There is no fallback in `transaction-service`: without an answer, nothing is saved.
- For the bank, payments are not even claimed while the circuit is open. They keep their place, and
  are sent as soon as the bank is back.
- For the chat, the search in past transactions is optional. The circuit skips it, and the model
  still answers.

**Rejected.** Automatic retries between services. The user is waiting, and 3 services in a row that each
try 3 times send 27 calls to the one that is already in trouble.

**Price.** Each instance has its own circuit, so each one must see 5 failures. A 429 ("too many
requests") is also ignored, although it asks for a pause.
