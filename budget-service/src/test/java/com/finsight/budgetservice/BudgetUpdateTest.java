package com.finsight.budgetservice;

import com.finsight.budgetservice.entity.OutboxEvent;
import com.finsight.budgetservice.repository.OutboxEventRepository;
import com.finsight.budgetservice.support.BudgetUser;
import com.finsight.budgetservice.support.Contracts;
import com.finsight.budgetservice.support.IntegrationTest;
import com.finsight.budgetservice.support.TransactionServiceStub;
import com.finsight.budgetservice.support.TransactionServiceStub.Reply;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.finsight.budgetservice.support.TransactionServiceStub.Reply.spent;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** How a budget follows the transactions it counts. */
@IntegrationTest
class BudgetUpdateTest {

    private static final Duration SOON = Duration.ofSeconds(15);

    @LocalServerPort
    private int port;

    @Autowired
    private TransactionServiceStub transactionService;

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private ConsumerFactory<String, String> consumerFactory;

    @Autowired
    private OutboxEventRepository outbox;

    @Autowired
    private MeterRegistry metrics;

    private BudgetUser user;

    @BeforeEach
    void setUp() {
        user = new BudgetUser(port);
        transactionService.reply(user.accountId, spent("0"));
    }

    @Test
    void newTransactionUpdatesTheBudget() {
        UUID budget = user.createdBudget();
        transactionService.reply(user.accountId, spent("30"));

        publish(user.transactionEvent("EXPENSE"));

        awaitSpent(budget, "30");
        assertThat(user.read(budget).alertSent()).isFalse();
    }

    @Test
    void asksForTheWholePeriodWithAnExclusiveEnd() {
        user.createdBudget();

        assertThat(transactionService.requests(user.accountId)).singleElement().asString()
                .contains("category=FOOD")
                .contains("startDate=2026-01-01T00:00:00")
                .contains("endDate=2026-02-01T00:00:00");
    }

    @Test
    void newBudgetCountsExistingTransactions() {
        transactionService.reply(user.accountId, spent("42"));

        assertThat(user.read(user.createdBudget()).spentAmount()).isEqualByComparingTo("42");
    }

    @Test
    void repeatedEventNeitherCountsTwiceNorAlertsTwice() {
        UUID budget = user.createdBudget();
        transactionService.reply(user.accountId, spent("85"));
        String event = user.transactionEvent("EXPENSE");

        publish(event);
        publish(event);

        await().atMost(SOON).until(() -> requestCount() == 3); // creation + 2 events
        await().during(Duration.ofSeconds(1)).atMost(SOON).untilAsserted(() -> {
            assertThat(user.read(budget).spentAmount()).isEqualByComparingTo("85");
            assertThat(alerts(budget)).hasSize(1);
        });
    }

    @Test
    void alertRespectsTheContract() throws Exception {
        UUID budget = user.createdBudget();
        transactionService.reply(user.accountId, spent("85"));

        user.refresh(budget).expectStatus().isOk();

        assertThat(alerts(budget)).hasSize(1);
        Contracts.assertRespected("budget.threshold.exceeded",
                alerts(budget).getFirst().getPayload(),
                "eventId", "budgetId", "userId", "occurredAt");
    }

    @Test
    void incomeDoesNotTriggerARecalculation() {
        UUID budget = user.createdBudget();
        transactionService.reply(user.accountId, spent("30"));

        // Same key, same partition: the income is handled first
        publish(user.transactionEvent("INCOME"));
        publish(user.transactionEvent("EXPENSE"));

        awaitSpent(budget, "30");
        assertThat(requestCount()).isEqualTo(2); // creation + 1 expense
    }

    @Test
    void slowRecalculationCannotOverwriteANewerTotal() {
        UUID budget = user.createdBudget();
        transactionService.reply(user.accountId,
                spent("10").after(Duration.ofMillis(1_500)), spent("20"));

        CompletableFuture<Void> slow = CompletableFuture.runAsync(
                () -> user.refresh(budget).expectStatus().isOk());
        await().atMost(SOON).until(() -> requestCount() == 2);
        user.refresh(budget).expectStatus().isOk();
        slow.join();

        assertThat(user.read(budget).spentAmount()).isEqualByComparingTo("20");
    }

    @Test
    void secondBudgetForTheSamePeriod_returns409() {
        user.createdBudget();

        user.createBudget().expectStatus().isEqualTo(409);
    }

    @Test
    void retriesAnEventAfterAShortOutage() {
        UUID budget = user.createdBudget();
        transactionService.reply(user.accountId, Reply.unavailable(), spent("30"));

        publish(user.transactionEvent("EXPENSE"));

        awaitSpent(budget, "30");
    }

    @Test
    void malformedEventGoesToTheDeadLetterTopicAndDoesNotBlockTheNextOne() {
        UUID budget = user.createdBudget();
        transactionService.reply(user.accountId, spent("30"));

        double deadLettersBefore = metrics.counter("kafka.dead.letters").count();

        publish("not json");
        publish(user.transactionEvent("EXPENSE"));

        awaitSpent(budget, "30");
        assertThat(deadLetters()).containsExactly("not json");
        assertThat(metrics.counter("kafka.dead.letters").count()).isEqualTo(deadLettersBefore + 1);
    }

    private void publish(String event) {
        kafka.send("transaction.created", user.id.toString(), event).join();
    }

    private void awaitSpent(UUID budget, String amount) {
        await().atMost(SOON).untilAsserted(() ->
                assertThat(user.read(budget).spentAmount()).isEqualByComparingTo(amount));
    }

    private int requestCount() {
        return transactionService.requests(user.accountId).size();
    }

    private List<OutboxEvent> alerts(UUID budget) {
        return outbox.findAll().stream()
                .filter(event -> event.getAggregateId().equals(budget.toString()))
                .toList();
    }

    private List<String> deadLetters() {
        List<String> events = new ArrayList<>();
        try (Consumer<String, String> consumer =
                     consumerFactory.createConsumer("test-" + UUID.randomUUID(), null)) {
            consumer.subscribe(List.of("transaction.created-dlt"));
            await().atMost(SOON).until(() -> {
                consumer.poll(Duration.ofMillis(500)).forEach(event -> {
                    if (user.id.toString().equals(event.key())) {
                        events.add(event.value());
                    }
                });
                return !events.isEmpty();
            });
        }
        return events;
    }
}
