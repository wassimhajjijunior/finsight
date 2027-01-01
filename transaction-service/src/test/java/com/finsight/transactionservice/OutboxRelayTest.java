package com.finsight.transactionservice;

import com.finsight.transactionservice.entity.OutboxEvent;
import com.finsight.transactionservice.repository.OutboxEventRepository;
import com.finsight.transactionservice.service.OutboxRelayService;
import com.finsight.transactionservice.support.IntegrationTest;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.ConsumerFactory;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@IntegrationTest
class OutboxRelayTest {

    @Autowired
    private OutboxRelayService relay;

    @Autowired
    private OutboxEventRepository outbox;

    @Autowired
    private ConsumerFactory<String, String> consumerFactory;

    /** Only this test uses the topic, so it sees every event that was sent. */
    private final String topic = "outbox-test-" + UUID.randomUUID();

    @Test
    void twoInstances_neverSendTheSameEvent() {
        int events = 40;
        int instances = 4;
        outbox.saveAll(IntStream.range(0, events)
                .mapToObj(i -> event("event-" + i, false, null)).toList());

        CyclicBarrier barrier = new CyclicBarrier(instances);
        CompletableFuture.allOf(Stream.generate(() -> CompletableFuture.runAsync(() -> {
            try {
                barrier.await();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            relay.relayEvents();
        }, runnable -> new Thread(runnable).start()))
                .limit(instances).toArray(CompletableFuture[]::new)).join();

        assertThat(keysSent(events)).hasSize(events).doesNotHaveDuplicates();
    }

    @Test
    void deletesOnlyOldPublishedEvents() {
        LocalDateTime now = LocalDateTime.now();
        UUID old = save(event("old", true, now.minusDays(8)));
        UUID recent = save(event("recent", true, now.minusDays(6)));
        UUID waiting = save(event("waiting", false, null));

        relay.deleteOldEvents();

        assertThat(outbox.findAllById(List.of(old, recent, waiting)))
                .extracting(OutboxEvent::getId).containsExactlyInAnyOrder(recent, waiting);
    }

    private OutboxEvent event(String key, boolean published, LocalDateTime publishedAt) {
        return OutboxEvent.builder()
                .aggregateId(key).aggregateType("Test").eventType(topic).payload("{}")
                .published(published).publishedAt(publishedAt)
                .build();
    }

    private UUID save(OutboxEvent event) {
        return outbox.save(event).getId();
    }

    /** Waits for the expected number, then a little longer to notice duplicates. */
    private List<String> keysSent(int expected) {
        Properties fromBeginning = new Properties();
        fromBeginning.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<String> keys = new ArrayList<>();
        try (Consumer<String, String> consumer = consumerFactory.createConsumer(
                "test-" + UUID.randomUUID(), null, null, fromBeginning)) {
            consumer.subscribe(List.of(topic));
            await().atMost(Duration.ofSeconds(20)).until(() -> {
                consumer.poll(Duration.ofMillis(500)).forEach(event -> keys.add(event.key()));
                return keys.size() >= expected;
            });
            consumer.poll(Duration.ofSeconds(1)).forEach(event -> keys.add(event.key()));
        }
        return keys;
    }
}
