package com.finsight.accountservice.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

import java.io.IOException;

@TestConfiguration(proxyBeanMethods = false)
public class BankStubConfiguration {

    @Bean
    BankStub bankStub() throws IOException {
        return new BankStub();
    }

    @Bean
    DynamicPropertyRegistrar bankUrl(BankStub bank) {
        return registry -> registry.add("bank.url", bank::url);
    }
}
