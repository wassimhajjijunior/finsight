package com.finsight.apigateway.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;

import java.io.IOException;
import java.util.List;

/** A real Redis for the rate limiter, and a stub in place of the services. */
@TestConfiguration(proxyBeanMethods = false)
public class TestInfrastructure {

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redis() {
        return new GenericContainer<>("redis:7").withExposedPorts(6379);
    }

    @Bean
    DownstreamStub downstream() throws IOException {
        return new DownstreamStub();
    }

    /** Spring's built-in static service list replaces Eureka. */
    @Bean
    DynamicPropertyRegistrar serviceLocations(DownstreamStub downstream) {
        return registry -> List.of("auth-service", "account-service").forEach(service ->
                registry.add("spring.cloud.discovery.client.simple.instances." + service + "[0].uri",
                        downstream::url));
    }
}
