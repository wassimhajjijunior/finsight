package com.finsight.apigateway.config;

import org.springframework.cloud.gateway.config.HttpClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
public class HttpClientConfig {

    /**
     * A restarted container can get a new address, but Docker's DNS says that an address is
     * valid for 10 minutes. Until then, requests would go to whoever has the old address.
     */
    @Bean
    public HttpClientCustomizer shortDnsCache() {
        return client -> client.resolver(
                resolver -> resolver.cacheMaxTimeToLive(Duration.ofSeconds(5)));
    }
}
