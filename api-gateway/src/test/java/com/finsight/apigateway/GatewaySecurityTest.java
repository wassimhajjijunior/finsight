package com.finsight.apigateway;

import com.finsight.apigateway.support.DownstreamStub;
import com.finsight.apigateway.support.IntegrationTest;
import com.sun.net.httpserver.Headers;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Services trust X-User-Id blindly, so the gateway must be the only one able to set it. */
@IntegrationTest
class GatewaySecurityTest {

    @LocalServerPort
    private int port;

    @Autowired
    private DownstreamStub downstream;

    private final String userId = UUID.randomUUID().toString();
    private WebTestClient client;

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(15))
                .build();
        downstream.reset();
    }

    @Test
    void identityComesFromTheTokenAndNotFromTheClient() {
        client.get().uri("/api/accounts")
                .header("Authorization", "Bearer " + token(IntegrationTest.JWT_SECRET, Duration.ofMinutes(5)))
                .header("X-User-Id", "victim")
                .header("X-User-Role", "ADMIN")
                .exchange().expectStatus().isOk();

        assertThat(downstream.received()).hasSize(1);
        Headers headers = downstream.received().getFirst().headers();
        assertThat(headers.get("X-User-Id")).containsExactly(userId);
        assertThat(headers.get("X-User-Role")).containsExactly("USER");
        assertThat(headers.get("Authorization")).isNull();
    }

    @Test
    void requestWithoutAValidToken_neverReachesAService() {
        String expired = token(IntegrationTest.JWT_SECRET, Duration.ofMinutes(-1));
        String signedByAnotherKey = token("another-key-another-key-another-key", Duration.ofMinutes(5));

        client.get().uri("/api/accounts").header("X-User-Id", "victim")
                .exchange().expectStatus().isUnauthorized();
        for (String token : List.of(expired, signedByAnotherKey, "not-a-token")) {
            client.get().uri("/api/accounts").header("Authorization", "Bearer " + token)
                    .exchange().expectStatus().isUnauthorized();
        }

        assertThat(downstream.received()).isEmpty();
    }

    @Test
    void loginIsRateLimited_evenWhenTheClientChangesItsIdentityHeader() {
        List<Integer> statuses = IntStream.range(0, 40)
                .mapToObj(i -> client.post().uri("/api/auth/login")
                        .header("X-User-Id", UUID.randomUUID().toString())
                        .exchange().returnResult(Void.class).getStatus())
                .map(HttpStatusCode::value)
                .toList();

        // 10 at once, then 1 per second
        assertThat(statuses).startsWith(200, 200, 200, 200, 200).contains(429);
        assertThat(downstream.received()).hasSizeLessThan(30)
                .allSatisfy(request -> assertThat(request.headers().get("X-User-Id")).isNull());
    }

    private String token(String secret, Duration lifetime) {
        return Jwts.builder()
                .subject(userId)
                .claim("email", "user@finsight.dev")
                .claim("role", "USER")
                .expiration(Date.from(Instant.now().plus(lifetime)))
                .signWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)))
                .compact();
    }
}
