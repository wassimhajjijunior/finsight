package com.finsight.notificationservice;

import com.finsight.notificationservice.support.Events;
import com.finsight.notificationservice.support.FakeMailSender;
import com.finsight.notificationservice.support.IntegrationTest;
import com.finsight.notificationservice.support.TestInfrastructure;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@IntegrationTest
class NotificationTest {

    private static final String TRANSACTIONS = "transaction.created";
    private static final String BUDGET_ALERTS = "budget.threshold.exceeded";
    private static final Duration SOON = Duration.ofSeconds(15);

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private ConsumerFactory<String, String> consumerFactory;

    @Autowired
    private FakeMailSender mail;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MeterRegistry metrics;

    private final String userId = UUID.randomUUID().toString();

    @Test
    void sameEventTwice_sendsOneEmail() {
        String event = Events.transactionCreated(newId(), userId);

        publish(TRANSACTIONS, event);
        publish(TRANSACTIONS, event);
        publish(TRANSACTIONS, Events.transactionCreated(newId(), userId));

        // Same partition: once the third event is handled, the first two are as well
        await().atMost(SOON).until(() -> processed(userId) == 2);
        assertThat(mail.subjectsSentTo(address(userId))).hasSize(2)
                .allSatisfy(subject -> assertThat(subject).contains("USD 12.5"));
    }

    @Test
    void twoAlertsForTheSameBudget_sendTwoEmails() {
        String budgetId = newId();

        publish(BUDGET_ALERTS, budgetId, Events.budgetThresholdExceeded(newId(), userId, budgetId));
        publish(BUDGET_ALERTS, budgetId, Events.budgetThresholdExceeded(newId(), userId, budgetId));

        await().atMost(SOON).untilAsserted(() ->
                assertThat(mail.subjectsSentTo(address(userId))).hasSize(2)
                        .allSatisfy(subject -> assertThat(subject).contains("Groceries", "85%")));
    }

    @Test
    void failedEmail_isRecordedThenRetried() {
        mail.failNext(address(userId), 1);

        publish(TRANSACTIONS, Events.transactionCreated(newId(), userId));

        await().atMost(SOON).untilAsserted(() ->
                assertThat(statuses(userId)).containsExactly("FAILED", "SENT"));
        assertThat(mail.subjectsSentTo(address(userId))).hasSize(1);
    }

    @Test
    void eventPublishedBeforeTheFirstStart_isNotMissed() {
        await().atMost(SOON).untilAsserted(() ->
                assertThat(mail.subjectsSentTo(address(TestInfrastructure.EARLY_USER))).hasSize(1));
    }

    @Test
    void malformedEventGoesToTheDeadLetterTopicAndDoesNotBlockTheNextOne() {
        double deadLettersBefore = metrics.counter("kafka.dead.letters").count();

        publish(TRANSACTIONS, "not json");
        publish(TRANSACTIONS, Events.transactionCreated(newId(), userId));

        await().atMost(SOON).untilAsserted(() ->
                assertThat(mail.subjectsSentTo(address(userId))).hasSize(1));
        assertThat(deadLetters()).containsExactly("not json");
        assertThat(metrics.counter("kafka.dead.letters").count()).isEqualTo(deadLettersBefore + 1);
    }

    private void publish(String topic, String event) {
        publish(topic, userId, event);
    }

    private void publish(String topic, String key, String event) {
        kafka.send(topic, key, event).join();
    }

    private int processed(String user) {
        return statuses(user).size();
    }

    private List<String> statuses(String user) {
        return jdbc.queryForList(
                "SELECT status FROM notification_log WHERE recipient_email = ? ORDER BY sent_at",
                String.class, address(user));
    }

    private static String address(String user) {
        return "user-" + user + "@finsight.dev";
    }

    private static String newId() {
        return UUID.randomUUID().toString();
    }

    private List<String> deadLetters() {
        List<String> events = new ArrayList<>();
        try (Consumer<String, String> consumer =
                     consumerFactory.createConsumer("test-" + newId(), null)) {
            consumer.subscribe(List.of(TRANSACTIONS + "-dlt"));
            await().atMost(SOON).until(() -> {
                consumer.poll(Duration.ofMillis(500)).forEach(event -> {
                    if (userId.equals(event.key())) {
                        events.add(event.value());
                    }
                });
                return !events.isEmpty();
            });
        }
        return events;
    }
}
