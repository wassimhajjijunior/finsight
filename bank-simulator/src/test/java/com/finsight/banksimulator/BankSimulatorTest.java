package com.finsight.banksimulator;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "bank.late-answer=500ms")
class BankSimulatorTest {

    private static final Duration LATE = Duration.ofMillis(500);

    @LocalServerPort
    private int port;

    private final UUID key = UUID.randomUUID();
    private RestTestClient client;

    @BeforeEach
    void connect() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @Test
    void acceptsAnOrdinaryPayment() {
        assertThat(decision("FR7630006000011234567890189").status())
                .isEqualTo(Decision.Status.ACCEPTED);
    }

    @Test
    void refusesWithAReason() {
        Decision decision = decision("FR7630006000011234567890002");

        assertThat(decision.status()).isEqualTo(Decision.Status.REFUSED);
        assertThat(decision.reason()).isNotBlank();
    }

    @Test
    void answersLateOnlyTheFirstTime() {
        Instant start = Instant.now();
        Decision late = decision("FR7630006000011234567890003");
        assertThat(Duration.between(start, Instant.now())).isGreaterThanOrEqualTo(LATE);

        start = Instant.now();
        assertThat(decision("FR7630006000011234567890003")).isEqualTo(late);
        assertThat(Duration.between(start, Instant.now())).isLessThan(LATE);
    }

    @Test
    void isUnavailableOnlyTheFirstTime() {
        pay("FR7630006000011234567890004").expectStatus().isEqualTo(503);

        assertThat(decision("FR7630006000011234567890004").status())
                .isEqualTo(Decision.Status.ACCEPTED);
    }

    private Decision decision(String iban) {
        return pay(iban).expectStatus().isOk()
                .expectBody(Decision.class).returnResult().getResponseBody();
    }

    private RestTestClient.ResponseSpec pay(String iban) {
        return client.post().uri("/payments")
                .header("Idempotency-Key", key.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("recipientIban", iban, "amount", 30, "currency", "EUR"))
                .exchange();
    }
}
