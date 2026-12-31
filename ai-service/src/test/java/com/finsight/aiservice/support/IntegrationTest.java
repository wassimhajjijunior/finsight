package com.finsight.aiservice.support;

import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Starts the whole service with a real PostgreSQL (pgvector) and Kafka.
 * Hugging Face and Groq are stubs: no key, no cost, no network.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Tag("integration")
@Import(TestInfrastructure.class)
@SpringBootTest(properties = {
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "management.tracing.export.enabled=false",
        "spring.ai.openai.api-key=not-a-key",
        "spring.ai.huggingface.api-key=not-a-key",
        "spring.ai.huggingface.read-timeout=1s"
})
public @interface IntegrationTest {
}
