package com.finsight.accountservice.support;

import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Starts the whole service on a random port, with a real PostgreSQL and Kafka, and a fake bank. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Tag("integration")
@Import({Containers.class, BankStubConfiguration.class})
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "bank.poll-delay=100ms",
        "bank.read-timeout=1s",
        "bank.retry-delay=1200ms",
        "bank.max-retry-delay=1200ms",
        "resilience4j.circuitbreaker.configs.default.wait-duration-in-open-state=500ms"
})
public @interface IntegrationTest {
}
