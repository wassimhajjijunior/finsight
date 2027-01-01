package com.finsight.transactionservice.service;

import com.finsight.transactionservice.entity.OutboxEvent;
import com.finsight.transactionservice.repository.OutboxEventRepository;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboxRelayServiceTest {

    @Mock
    private OutboxEventRepository outbox;

    @Mock
    private KafkaTemplate<String, String> kafka;

    @InjectMocks
    private OutboxRelayService relay;

    private final OutboxEvent first = event("first");
    private final OutboxEvent second = event("second");

    @BeforeEach
    void twoEventsAreWaiting() {
        when(outbox.lockUnpublished(anyInt())).thenReturn(List.of(first, second));
    }

    @Test
    void stopsAtTheFirstTimeoutWhenKafkaIsDown() {
        when(kafka.send("topic", "first", "{}"))
                .thenReturn(CompletableFuture.failedFuture(new TimeoutException("no answer")));

        relay.relayEvents();

        verify(kafka, never()).send("topic", "second", "{}");
        verify(outbox, never()).markAsPublished(any(), any());
    }

    @Test
    void oneImpossibleEventDoesNotBlockTheOthers() {
        when(kafka.send("topic", "first", "{}"))
                .thenReturn(CompletableFuture.failedFuture(new RecordTooLargeException("too large")));
        when(kafka.send("topic", "second", "{}"))
                .thenReturn(CompletableFuture.completedFuture(null));

        relay.relayEvents();

        verify(outbox).markAsPublished(eq(List.of(second.getId())), any());
    }

    private static OutboxEvent event(String key) {
        return OutboxEvent.builder().id(UUID.randomUUID())
                .aggregateId(key).eventType("topic").payload("{}")
                .build();
    }
}
