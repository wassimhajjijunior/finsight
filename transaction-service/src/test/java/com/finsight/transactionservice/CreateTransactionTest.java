package com.finsight.transactionservice;

import com.finsight.transactionservice.client.AccountClient;
import com.finsight.transactionservice.entity.OutboxEvent;
import com.finsight.transactionservice.repository.OutboxEventRepository;
import com.finsight.transactionservice.repository.TransactionRepository;
import com.finsight.transactionservice.support.Contracts;
import com.finsight.transactionservice.support.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

@IntegrationTest
class CreateTransactionTest {

    @LocalServerPort
    private int port;

    @Autowired
    private AccountClient accountClient;

    @Autowired
    private TransactionRepository transactions;

    @Autowired
    private OutboxEventRepository outbox;

    @Autowired
    private ConsumerFactory<String, String> consumerFactory;

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();

        AccountClient.AccountDto account = new AccountClient.AccountDto();
        account.setId(accountId);
        account.setCurrency("USD");
        when(accountClient.getActiveAccount(eq(accountId), any())).thenReturn(account);
    }

    @Test
    void publishesTheEventToKafka() throws Exception {
        String created = new String(create("USD").expectStatus().isCreated()
                .expectBody().returnResult().getResponseBody());
        String transactionId = JsonPath.read(created, "$.id");
        assertThat((String) JsonPath.read(created, "$.createdAt")).isNotBlank();

        ConsumerRecord<String, String> event = awaitEvent(transactionId);

        Map<String, Object> payload = JsonPath.read(event.value(), "$");
        assertThat(payload)
                .containsEntry("transactionId", transactionId)
                .containsEntry("userId", userId.toString())
                .containsEntry("accountId", accountId.toString());
        assertThat((String) payload.get("eventId")).isNotEqualTo(transactionId);
        Contracts.assertRespected("transaction.created", event.value(),
                "eventId", "transactionId", "userId", "accountId", "occurredAt");
    }

    @Test
    void savesNothingWhenTheEventCannotBeStored() {
        doThrow(new DataAccessResourceFailureException("outbox unavailable"))
                .when(outbox).save(any(OutboxEvent.class));

        create("USD").expectStatus().is5xxServerError();

        assertThat(savedTransactions()).isZero();
    }

    @Test
    void rejectsACurrencyOtherThanTheAccounts() {
        create("EUR").expectStatus().isBadRequest();

        assertThat(savedTransactions()).isZero();
    }

    private RestTestClient.ResponseSpec create(String currency) {
        return client.post().uri("/transactions")
                .header("X-User-Id", userId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("accountId", accountId, "type", "EXPENSE", "category", "FOOD",
                        "amount", 12.5, "currency", currency,
                        "description", "Weekly shopping", "merchant", "Market",
                        "transactionDate", "2026-01-15T12:00:00"))
                .exchange();
    }

    private long savedTransactions() {
        return transactions.findByUserIdOrderByTransactionDateDesc(userId, Pageable.unpaged())
                .getTotalElements();
    }

    /** The relay polls the outbox every 5 seconds. */
    private ConsumerRecord<String, String> awaitEvent(String key) {
        Properties fromBeginning = new Properties();
        fromBeginning.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");

        List<ConsumerRecord<String, String>> matching = new ArrayList<>();
        try (Consumer<String, String> consumer = consumerFactory.createConsumer(
                "test-" + UUID.randomUUID(), null, null, fromBeginning)) {
            consumer.subscribe(List.of("transaction.created"));
            await().atMost(Duration.ofSeconds(20)).until(() -> {
                consumer.poll(Duration.ofMillis(500)).forEach(event -> {
                    if (key.equals(event.key())) {
                        matching.add(event);
                    }
                });
                return !matching.isEmpty();
            });
        }
        return matching.getFirst();
    }
}
