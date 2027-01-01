package com.finsight.transactionservice;

import com.finsight.transactionservice.support.AccountServiceStub;
import com.finsight.transactionservice.support.AccountServiceStub.Reply;
import com.finsight.transactionservice.support.IntegrationTest;
import com.zaxxer.hikari.HikariDataSource;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@IntegrationTest
class AccountServiceOutageTest {

    private static final Duration SLOW = Duration.ofSeconds(2);

    @LocalServerPort
    private int port;

    @Autowired
    private AccountServiceStub accountService;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    @Autowired
    private HikariDataSource database;

    @Autowired
    private JdbcTemplate jdbc;

    private final UUID accountId = UUID.randomUUID();
    private RestTestClient client;

    @BeforeEach
    void setUp() {
        closeCircuits();
        // Apache's client, the default here, silently sends a request again after a 503
        client = RestTestClient.bindToServer(new JdkClientHttpRequestFactory())
                .baseUrl("http://localhost:" + port).build();
        accountService.reply(accountId, Reply.activeIn("USD"));
    }

    /** The application is shared between tests, so an open circuit would leak into the next one. */
    @AfterEach
    void closeCircuits() {
        circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    /** Otherwise a few slow calls take the whole pool, and even reading transactions stops. */
    @Test
    void holdsNoDatabaseConnectionWhileItWaits() {
        accountService.reply(accountId, Reply.activeIn("USD").after(SLOW));
        // The relay holds a connection while it sends events left by other tests
        await().until(() -> jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE NOT published", Integer.class) == 0);

        CompletableFuture<Integer> creation =
                CompletableFuture.supplyAsync(() -> createIn(accountId));
        await().until(() -> accountService.calls(accountId) == 1);

        await().atMost(SLOW.dividedBy(2)).pollInterval(Duration.ofMillis(20))
                .until(() -> database.getHikariPoolMXBean().getActiveConnections() == 0);
        assertThat(creation.join()).isEqualTo(201);
    }

    @Test
    void givesUpWhenTheAnswerIsTooLate() {
        accountService.reply(accountId, Reply.activeIn("USD").after(Duration.ofSeconds(10)));
        long start = System.nanoTime();

        assertThat(createIn(accountId)).isEqualTo(503);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(6));
    }

    @Test
    void stopsCallingAfterRepeatedFailures() {
        accountService.reply(accountId, Reply.error(503));

        for (int i = 0; i < 6; i++) {
            assertThat(createIn(accountId)).isEqualTo(503);
        }

        assertThat(accountService.calls(accountId)).isEqualTo(5);
    }

    /** A 404 is a correct answer. If it counted as a failure, one user could block everyone. */
    @Test
    void unknownAccountsDoNotOpenTheCircuit() {
        for (int i = 0; i < 10; i++) {
            assertThat(createIn(UUID.randomUUID())).isEqualTo(404);
        }

        assertThat(createIn(accountId)).isEqualTo(201);
    }

    private int createIn(UUID account) {
        return client.post().uri("/transactions")
                .header("X-User-Id", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("accountId", account, "type", "EXPENSE", "category", "FOOD",
                        "amount", 10, "currency", "USD"))
                .exchange().returnResult().getStatus().value();
    }
}
