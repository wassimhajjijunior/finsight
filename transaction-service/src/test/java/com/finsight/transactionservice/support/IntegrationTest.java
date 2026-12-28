package com.finsight.transactionservice.support;

import com.finsight.transactionservice.client.AccountClient;
import com.finsight.transactionservice.repository.OutboxEventRepository;
import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Starts the whole service on a random port, with a real PostgreSQL and Kafka.
 * Only the call to account-service is replaced.
 *
 * All tests share this one annotation, so Spring starts the application and the
 * containers once and reuses them. Tests stay independent by using random user IDs.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Tag("integration")
@Import(Containers.class)
@MockitoBean(types = AccountClient.class)
@MockitoSpyBean(types = OutboxEventRepository.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false"
})
public @interface IntegrationTest {
}
