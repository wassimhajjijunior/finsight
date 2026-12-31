package com.finsight.accountservice;

import com.finsight.accountservice.entity.Account;
import com.finsight.accountservice.event.TransactionCreatedEvent;
import com.finsight.accountservice.event.TransactionCreatedEvent.TransactionType;
import com.finsight.accountservice.repository.AccountRepository;
import com.finsight.accountservice.service.BalanceService;
import com.finsight.accountservice.support.Contracts;
import com.finsight.accountservice.support.IntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** How a balance follows the transactions of its account. */
@IntegrationTest
class AccountBalanceTest {

    private static final Duration SOON = Duration.ofSeconds(15);

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private ConsumerFactory<String, String> consumerFactory;

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private BalanceService balanceService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MeterRegistry metrics;

    private final UUID userId = UUID.randomUUID();
    private UUID accountId;

    @BeforeEach
    void emptyAccount() {
        accountId = accounts.save(Account.builder()
                .userId(userId).name("Main").currency("USD").balance(BigDecimal.ZERO)
                .type(Account.AccountType.CHECKING).status(Account.AccountStatus.ACTIVE)
                .build()).getId();
    }

    @Test
    void incomeIsAddedAndExpenseIsSubtracted() {
        publish(event(newId(), accountId, "INCOME", "100.10"));
        publish(event(newId(), accountId, "EXPENSE", "30.05"));

        awaitBalance("70.05");
    }

    @Test
    void sameEventTwice_isCountedOnce() {
        String event = event(newId(), accountId, "INCOME", "100");

        publish(event);
        publish(event);
        publish(event(newId(), accountId, "EXPENSE", "1"));

        // Same partition: once the expense is counted, both copies were handled
        awaitBalance("99");
    }

    @Test
    void transferDoesNotChangeTheBalance() {
        publish(event(newId(), accountId, "TRANSFER", "500"));
        publish(event(newId(), accountId, "INCOME", "10"));

        awaitBalance("10");
    }

    @Test
    void simultaneousTransactions_areAllCounted() throws Exception {
        int transactions = 10;
        CyclicBarrier barrier = new CyclicBarrier(transactions);

        try (ExecutorService executor = Executors.newFixedThreadPool(transactions)) {
            List<Future<?>> results = new ArrayList<>();
            for (int i = 0; i < transactions; i++) {
                results.add(executor.submit(() -> {
                    barrier.await();
                    balanceService.apply(new TransactionCreatedEvent(
                            newId(), userId, accountId, TransactionType.INCOME, BigDecimal.ONE));
                    return null;
                }));
            }
            for (Future<?> result : results) {
                result.get();
            }
        }

        assertThat(balance()).isEqualByComparingTo("10");
    }

    @Test
    void eventForAnUnknownAccount_isKeptInTheDeadLetterTopicAndNotMarkedAsProcessed() {
        String eventId = newId();
        String event = event(eventId, UUID.randomUUID(), "INCOME", "10");
        double deadLettersBefore = metrics.counter("kafka.dead.letters").count();

        publish(event);
        publish("not json");
        publish(event(newId(), accountId, "INCOME", "5"));

        awaitBalance("5");
        assertThat(deadLetters(2)).containsExactlyInAnyOrder(event, "not json");
        assertThat(metrics.counter("kafka.dead.letters").count()).isEqualTo(deadLettersBefore + 2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM processed_events WHERE event_id = ?",
                Integer.class, eventId)).isZero();
    }

    private void publish(String event) {
        kafka.send("transaction.created", userId.toString(), event).join();
    }

    private String event(String eventId, UUID account, String type, String amount) {
        return Contracts.event("transaction.created", Map.of(
                "eventId", eventId, "userId", userId.toString(), "accountId", account.toString(),
                "type", type, "amount", new BigDecimal(amount)));
    }

    private void awaitBalance(String amount) {
        await().atMost(SOON).untilAsserted(() ->
                assertThat(balance()).isEqualByComparingTo(amount));
    }

    private BigDecimal balance() {
        return accounts.findById(accountId).orElseThrow().getBalance();
    }

    private static String newId() {
        return UUID.randomUUID().toString();
    }

    private List<String> deadLetters(int expected) {
        List<String> events = new ArrayList<>();
        try (Consumer<String, String> consumer =
                     consumerFactory.createConsumer("test-" + newId(), null)) {
            consumer.subscribe(List.of("transaction.created-dlt"));
            await().atMost(SOON).until(() -> {
                consumer.poll(Duration.ofMillis(500)).forEach(event -> {
                    if (userId.toString().equals(event.key())) {
                        events.add(event.value());
                    }
                });
                return events.size() >= expected;
            });
        }
        return events;
    }
}
