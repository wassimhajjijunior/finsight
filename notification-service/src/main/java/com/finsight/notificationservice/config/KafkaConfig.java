package com.finsight.notificationservice.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ConsumerAwareRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Slf4j
@Configuration
public class KafkaConfig {

    /**
     * Retry a failed event after 1s, 3s, 9s and 27s, then move it to a dead-letter
     * topic, where it can be inspected and replayed instead of being lost.
     *
     * Retries block the partition, which keeps events in order but delays the ones
     * behind. Events that can never succeed therefore skip the retries.
     */
    @Bean
    public CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate,
                                                MeterRegistry meterRegistry) {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000, 3.0);
        backOff.setMaxAttempts(4);

        DeadLetterPublishingRecoverer toDeadLetterTopic =
                new DeadLetterPublishingRecoverer(kafkaTemplate);
        // Created at startup: Prometheus cannot see an increase if it never saw the 0
        Counter deadLetters = meterRegistry.counter("kafka.dead.letters");
        ConsumerAwareRecordRecoverer recoverer = (event, consumer, failure) -> {
            toDeadLetterTopic.accept(event, consumer, failure);
            deadLetters.increment();
            log.error("Event moved to the dead-letter topic: topic={} offset={} key={}",
                    event.topic(), event.offset(), event.key(), failure);
        };

        DefaultErrorHandler errorHandler = new DefaultErrorHandler(recoverer, backOff);
        errorHandler.addNotRetryableExceptions(
                JsonProcessingException.class, IllegalArgumentException.class);
        return errorHandler;
    }
}
