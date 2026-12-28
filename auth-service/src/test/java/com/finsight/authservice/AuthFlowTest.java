package com.finsight.authservice;

import com.finsight.authservice.support.IntegrationTest;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@IntegrationTest
class AuthFlowTest {

    private record Tokens(String accessToken, String refreshToken, long expiresIn) {
    }

    @LocalServerPort
    private int port;

    private final String email = "user-" + UUID.randomUUID() + "@finsight.dev";
    private RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @Test
    void sameEmailInAnotherCase_returns409() {
        register(email).expectStatus().isCreated();

        register(email.toUpperCase()).expectStatus().isEqualTo(409);
    }

    @Test
    void simultaneousRegistrations_createOneUser() throws Exception {
        List<Integer> statuses = simultaneously(6, () -> status(register(email)));

        assertThat(statuses).containsOnlyOnce(201);
        assertThat(Collections.frequency(statuses, 409)).isEqualTo(5);
    }

    @Test
    void loginWorksWithAnyCaseAndRejectsAWrongPassword() {
        register(email).expectStatus().isCreated();

        login(email.toUpperCase(), "password123").expectStatus().isOk();
        login(email, "wrong-password").expectStatus().isUnauthorized();
    }

    @Test
    void refreshTokenIsReplacedEachTimeItIsUsed() {
        Tokens first = tokens(register(email));
        Tokens second = tokens(refresh(first.refreshToken()));

        refresh(first.refreshToken()).expectStatus().isUnauthorized();
        refresh(second.refreshToken()).expectStatus().isOk();
    }

    @Test
    void simultaneousRefreshes_acceptTheTokenOnce() throws Exception {
        String token = tokens(register(email)).refreshToken();

        List<Integer> statuses = simultaneously(12, () -> status(refresh(token)));

        assertThat(statuses).containsOnlyOnce(200);
        assertThat(Collections.frequency(statuses, 401)).isEqualTo(11);
    }

    @Test
    void logoutCancelsTheRefreshToken() {
        String token = tokens(register(email)).refreshToken();

        post("/auth/logout", Map.of("refreshToken", token)).expectStatus().isNoContent();

        refresh(token).expectStatus().isUnauthorized();
    }

    @Test
    void expiresInIsTheRealLifetimeOfTheToken() {
        Tokens tokens = tokens(register(email));

        DocumentContext claims = JsonPath.parse(new String(
                Base64.getUrlDecoder().decode(tokens.accessToken().split("\\.")[1])));
        long lifetime = claims.<Number>read("$.exp").longValue()
                - claims.<Number>read("$.iat").longValue();

        assertThat(lifetime).isCloseTo(tokens.expiresIn(), within(1L));
    }

    private RestTestClient.ResponseSpec register(String email) {
        return post("/auth/register", Map.of("firstName", "Test", "lastName", "User",
                "email", email, "password", "password123"));
    }

    private RestTestClient.ResponseSpec login(String email, String password) {
        return post("/auth/login", Map.of("email", email, "password", password));
    }

    private RestTestClient.ResponseSpec refresh(String refreshToken) {
        return post("/auth/refresh", Map.of("refreshToken", refreshToken));
    }

    private RestTestClient.ResponseSpec post(String path, Map<String, String> body) {
        return client.post().uri(path).contentType(MediaType.APPLICATION_JSON).body(body).exchange();
    }

    private Tokens tokens(RestTestClient.ResponseSpec response) {
        return response.expectStatus().is2xxSuccessful()
                .expectBody(Tokens.class).returnResult().getResponseBody();
    }

    private int status(RestTestClient.ResponseSpec response) {
        return response.expectBody().returnResult().getStatus().value();
    }

    /** The barrier makes every thread wait for the others, so the requests really overlap. */
    private List<Integer> simultaneously(int times, Supplier<Integer> request) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(times);
        try (ExecutorService executor = Executors.newFixedThreadPool(times)) {
            List<Future<Integer>> results = IntStream.range(0, times)
                    .mapToObj(i -> executor.submit(() -> {
                        barrier.await();
                        return request.get();
                    }))
                    .toList();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> result : results) {
                statuses.add(result.get());
            }
            return statuses;
        }
    }
}
