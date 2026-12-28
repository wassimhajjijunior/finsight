package com.finsight.accountservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("bank")
public record BankProperties(
        String url,
        Duration connectTimeout,
        Duration readTimeout,
        Duration retryDelay,
        Duration maxRetryDelay) {
}
