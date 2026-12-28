package com.finsight.notificationservice.support;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Same images as docker-compose.yml, so tests run against what the project really uses. */
@TestConfiguration(proxyBeanMethods = false)
public class TestInfrastructure {

    public static final String EARLY_USER = "early";

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:16-alpine");
    }

    @Bean
    @ServiceConnection
    ConfluentKafkaContainer kafka() {
        return new ConfluentKafkaContainer("confluentinc/cp-kafka:7.6.0");
    }

    @Bean
    FakeMailSender mailSender() {
        return new FakeMailSender();
    }

    /** Runs before the Kafka listeners start, like an event sent while the service was down. */
    @Bean
    SmartInitializingSingleton eventPublishedBeforeTheFirstStart(KafkaTemplate<String, String> kafka) {
        return () -> kafka.send("transaction.created", EARLY_USER,
                Events.transactionCreated("early-event", EARLY_USER)).join();
    }
}
