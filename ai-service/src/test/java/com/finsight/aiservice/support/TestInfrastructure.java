package com.finsight.aiservice.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;

/** Same images as docker-compose.yml, so tests run against what the project really uses. */
@TestConfiguration(proxyBeanMethods = false)
public class TestInfrastructure {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg16")
                .asCompatibleSubstituteFor("postgres"));
    }

    @Bean
    @ServiceConnection
    ConfluentKafkaContainer kafka() {
        return new ConfluentKafkaContainer("confluentinc/cp-kafka:7.6.0");
    }

    @Bean
    HuggingFaceStub huggingFace() throws IOException {
        return new HuggingFaceStub();
    }

    @Bean
    DynamicPropertyRegistrar huggingFaceUrl(HuggingFaceStub huggingFace) {
        return registry -> registry.add("spring.ai.huggingface.base-url", huggingFace::url);
    }

    @Bean
    GroqStub groq() throws IOException {
        return new GroqStub();
    }

    @Bean
    DynamicPropertyRegistrar groqUrl(GroqStub groq) {
        return registry -> registry.add("spring.ai.openai.base-url", groq::url);
    }
}
