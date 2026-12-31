package com.finsight.transactionservice.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

import java.io.IOException;

@TestConfiguration(proxyBeanMethods = false)
public class AccountServiceStubConfiguration {

    @Bean
    AccountServiceStub accountServiceStub() throws IOException {
        return new AccountServiceStub();
    }

    /** With a URL set, Feign calls it directly instead of asking Eureka. */
    @Bean
    DynamicPropertyRegistrar accountServiceUrl(AccountServiceStub accountService) {
        return registry -> registry.add(
                "spring.cloud.openfeign.client.config.account-service.url", accountService::url);
    }
}
