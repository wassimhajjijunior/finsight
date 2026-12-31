package com.finsight.transactionservice.service;

import com.finsight.transactionservice.entity.OutboxEvent;
import com.finsight.transactionservice.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.common.errors.RetriableException;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class OutboxRelayService {

    private static final int BATCH_SIZE = 100;
    private static final int DAYS_TO_KEEP = 7;

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;

    /**
     * Sends the events saved by the business transactions. If this stops after sending and
     * before the commit, the events are sent again, so consumers must accept duplicates.
     */
    @Scheduled(fixedDelay = 5000)
    @Transactional
    public void relayEvents() {
        List<UUID> published = new ArrayList<>();
        for (OutboxEvent event : outboxEventRepository.lockUnpublished(BATCH_SIZE)) {
            try {
                kafkaTemplate.send(event.getEventType(), event.getAggregateId(), event.getPayload())
                        .join();
                published.add(event.getId());
            } catch (Exception e) {
                log.error("Event not published, it will be retried: id={} type={}",
                        event.getId(), event.getEventType(), e);
                // Kafka does not answer: each event left would wait for the same timeout,
                // with the database transaction still open
                if (NestedExceptionUtils.getMostSpecificCause(e) instanceof RetriableException) {
                    break;
                }
            }
        }

        if (!published.isEmpty()) {
            outboxEventRepository.markAsPublished(published, LocalDateTime.now());
            log.info("Published {} outbox events", published.size());
        }
    }

    @Scheduled(cron = "0 0 3 * * *")
    @Transactional
    public void deleteOldEvents() {
        int deleted = outboxEventRepository.deletePublishedBefore(
                LocalDateTime.now().minusDays(DAYS_TO_KEEP));
        log.info("Deleted {} old outbox events", deleted);
    }
}
