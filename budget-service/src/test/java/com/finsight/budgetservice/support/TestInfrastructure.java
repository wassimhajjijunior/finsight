package com.finsight.budgetservice.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;

/** Same images as docker-compose.yml, so tests run against what the project really uses. */
@TestConfiguration(proxyBeanMethods = false)
public class TestInfrastructure {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:15");
    }

    @Bean
    @ServiceConnection
    ConfluentKafkaContainer kafka() {
        return new ConfluentKafkaContainer("confluentinc/cp-kafka:7.6.0");
    }

    @Bean
    TransactionServiceStub transactionService() throws IOException {
        return new TransactionServiceStub();
    }

    /** With a URL set, Feign calls it directly instead of asking Eureka. */
    @Bean
    DynamicPropertyRegistrar transactionServiceUrl(TransactionServiceStub transactionService) {
        return registry -> registry.add(
                "spring.cloud.openfeign.client.config.transaction-service.url",
                transactionService::url);
    }
}
