package com.finsight.apigateway;

import com.finsight.apigateway.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
class DnsCacheTest {

    /** The client that the gateway uses to call every service. */
    @Autowired
    private HttpClient httpClient;

    @Test
    void forgetsTheAddressOfAServiceAfterAFewSeconds() {
        assertThat(httpClient.configuration().getNameResolverProvider().cacheMaxTimeToLive())
                .isLessThanOrEqualTo(Duration.ofSeconds(5));
    }
}
