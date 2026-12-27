package com.finsight.notificationservice.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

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
    public CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate) {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000, 3.0);
        backOff.setMaxAttempts(4);

        DefaultErrorHandler errorHandler = new DefaultErrorHandler(
                new DeadLetterPublishingRecoverer(kafkaTemplate), backOff);
        errorHandler.addNotRetryableExceptions(
                JsonProcessingException.class, IllegalArgumentException.class);
        return errorHandler;
    }
}
