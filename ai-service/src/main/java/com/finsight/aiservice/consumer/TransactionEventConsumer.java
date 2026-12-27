package com.finsight.aiservice.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finsight.aiservice.service.EmbeddingService;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.Span;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class TransactionEventConsumer {

    private final EmbeddingService embeddingService;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Tracer tracer;

    @KafkaListener(
            topics = "transaction.created",
            groupId = "ai-service-group"
    )
    @Transactional
    public void handleTransactionCreated(
            @Payload String payload) {

        String eventId = null;
        try {
            Map<String, Object> event = objectMapper.readValue(
                    payload,
                    new com.fasterxml.jackson.core.type.TypeReference<>() {}
            );

            eventId = (String) event.get("eventId");
            if (eventId == null) {
                throw new IllegalArgumentException("transaction.created event has no eventId");
            }

            // One atomic statement decides who is first; it rolls back if indexing fails
            int inserted = jdbcTemplate.update(
                    "INSERT INTO processed_events(event_id) VALUES (?) " +
                            "ON CONFLICT (event_id) DO NOTHING", eventId);
            if (inserted == 0) {
                log.info("Duplicate event skipped: {}", eventId);
                return;
            }

            String transactionId = (String) event.get("transactionId");
            String userId = (String) event.get("userId");

            Span span = tracer.nextSpan()
                    .name("index-transaction-for-rag")
                    .tag("transactionId", transactionId != null ? transactionId : "unknown")
                    .tag("userId", userId != null ? userId : "unknown")
                    .tag("eventId", eventId)
                    .start();

            try (Tracer.SpanInScope ws = tracer.withSpan(span)) {
                embeddingService.indexTransaction(event);
            } finally {
                span.end();
            }

            log.info("Transaction indexed for RAG: eventId={}", eventId);

        } catch (Exception e) {
            log.error("Failed to index transaction event: {}",
                    eventId, e);
            throw new RuntimeException(
                    "Failed to process transaction event", e);
        }
    }
}