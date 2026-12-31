package com.finsight.aiservice;

import com.finsight.aiservice.service.EmbeddingService;
import com.finsight.aiservice.support.Contracts;
import com.finsight.aiservice.support.HuggingFaceStub;
import com.finsight.aiservice.support.IntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@IntegrationTest
class TransactionIndexingTest {

    private static final Duration SOON = Duration.ofSeconds(15);

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private EmbeddingService embeddings;

    @Autowired
    private HuggingFaceStub huggingFace;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MeterRegistry metrics;

    private final String userId = newId();

    @Test
    void sameEventTwice_isIndexedOnce() {
        String event = event(userId, "Market");

        publish(event);
        publish(event);
        publish(event(userId, "Bakery"));

        // Same partition: once the third event is handled, the first two are as well
        await().atMost(SOON).untilAsserted(() ->
                assertThat(indexedTexts(userId)).anyMatch(text -> text.contains("Bakery")));
        assertThat(indexedTexts(userId)).hasSize(2).allSatisfy(text -> assertThat(text)
                .contains("EXPENSE", "12.5", "USD", "FOOD", "Weekly shopping", "2026-01-15"));
    }

    @Test
    void failedEmbedding_isRetried() {
        huggingFace.failOnceFor("Shop-" + userId);

        publish(event(userId, "Shop-" + userId));

        await().atMost(SOON).untilAsserted(() ->
                assertThat(indexedTexts(userId)).hasSize(1));
    }

    @Test
    void malformedEvent_isCountedAsADeadLetterAndDoesNotBlockTheNextOne() {
        double deadLettersBefore = metrics.counter("kafka.dead.letters").count();

        publish("not json");
        publish(event(userId, "Market"));

        await().atMost(SOON).untilAsserted(() ->
                assertThat(indexedTexts(userId)).hasSize(1));
        assertThat(metrics.counter("kafka.dead.letters").count()).isEqualTo(deadLettersBefore + 1);
    }

    @Test
    void searchNeverReturnsAnotherUsersTransactions() {
        String otherUser = newId();
        publish(event(userId, "Mine"));
        publish(event(otherUser, "Theirs"));
        await().atMost(SOON).until(() ->
                indexedTexts(userId).size() == 1 && indexedTexts(otherUser).size() == 1);

        List<Document> found = embeddings.retrieveRelevantTransactions("food", userId, 100);

        assertThat(found).singleElement()
                .satisfies(document -> assertThat(document.getText()).contains("Mine"));
    }

    private void publish(String event) {
        kafka.send("transaction.created", userId, event).join();
    }

    private List<String> indexedTexts(String user) {
        return jdbc.queryForList(
                "SELECT content FROM transaction_embeddings WHERE metadata->>'userId' = ?",
                String.class, user);
    }

    private static String event(String user, String merchant) {
        return Contracts.event("transaction.created", Map.of(
                "eventId", newId(), "transactionId", newId(), "userId", user, "merchant", merchant));
    }

    private static String newId() {
        return UUID.randomUUID().toString();
    }
}
