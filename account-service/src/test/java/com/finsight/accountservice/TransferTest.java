package com.finsight.accountservice;

import com.finsight.accountservice.entity.Account;
import com.finsight.accountservice.repository.AccountRepository;
import com.finsight.accountservice.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
class TransferTest {

    private record TransferView(UUID id, LocalDateTime createdAt) {
    }

    private record Result(int status, UUID transferId) {
    }

    @LocalServerPort
    private int port;

    @Autowired
    private AccountRepository accounts;

    private final UUID userId = UUID.randomUUID();
    private RestTestClient client;
    private UUID checking;
    private UUID savings;

    @BeforeEach
    void checkingHas100AndSavingsIsEmpty() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
        checking = account(userId, "100", "USD", Account.AccountStatus.ACTIVE);
        savings = account(userId, "0", "USD", Account.AccountStatus.ACTIVE);
    }

    @Test
    void movesMoneyBetweenTheUsersAccounts() {
        TransferView transfer = send(checking, savings, "30.25", newKey())
                .expectStatus().isCreated()
                .expectBody(TransferView.class).returnResult().getResponseBody();

        assertThat(transfer.createdAt()).isNotNull();
        assertBalances("69.75", "30.25");
    }

    @Test
    void refusesToSpendMoreThanTheBalance() {
        assertThat(transfer(checking, savings, "100.01", newKey()).status()).isEqualTo(409);

        assertBalances("100", "0");
    }

    @Test
    void neverTouchesAnotherUsersAccount() {
        UUID stranger = account(UUID.randomUUID(), "500", "USD", Account.AccountStatus.ACTIVE);

        assertThat(transfer(stranger, checking, "10", newKey()).status()).isEqualTo(404);
        assertThat(transfer(checking, stranger, "10", newKey()).status()).isEqualTo(404);

        assertThat(balance(stranger)).isEqualByComparingTo("500");
        assertBalances("100", "0");
    }

    @Test
    void refusesTransfersThatMakeNoSense() {
        UUID euros = account(userId, "0", "EUR", Account.AccountStatus.ACTIVE);
        UUID frozen = account(userId, "0", "USD", Account.AccountStatus.FROZEN);

        assertThat(transfer(checking, checking, "10", newKey()).status()).isEqualTo(400);
        assertThat(transfer(checking, euros, "10", newKey()).status()).isEqualTo(400);
        assertThat(transfer(checking, frozen, "10", newKey()).status()).isEqualTo(409);
        assertThat(transfer(checking, savings, "-10", newKey()).status()).isEqualTo(400);

        assertBalances("100", "0");
    }

    @Test
    void requiresAnIdempotencyKey() {
        client.post().uri("/accounts/{id}/transfers", checking)
                .header("X-User-Id", userId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("toAccountId", savings, "amount", "10"))
                .exchange().expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail.field").isEqualTo("Idempotency-Key");
    }

    @Test
    void repeatedRequest_movesTheMoneyOnce() {
        UUID key = newKey();

        Result first = transfer(checking, savings, "60", key);
        Result retry = transfer(checking, savings, "60", key);

        // The balance no longer covers 60, but a retry is not a new transfer
        assertThat(first.status()).isEqualTo(201);
        assertThat(retry).isEqualTo(first);
        assertBalances("40", "60");
    }

    @Test
    void sameKeyForAnotherTransfer_isRefused() {
        UUID key = newKey();
        transfer(checking, savings, "10", key);

        assertThat(transfer(checking, savings, "20", key).status()).isEqualTo(409);

        assertBalances("90", "10");
    }

    @Test
    void simultaneousCopiesOfOneRequest_moveTheMoneyOnce() throws Exception {
        UUID key = newKey();

        List<Result> results = simultaneously(8, i -> transfer(checking, savings, "10", key));

        assertThat(results).hasSize(8).containsOnly(results.getFirst());
        assertThat(results.getFirst().status()).isEqualTo(201);
        assertBalances("90", "10");
    }

    @Test
    void simultaneousTransfers_cannotSpendTheSameMoney() throws Exception {
        List<Integer> statuses = simultaneously(8,
                i -> transfer(checking, savings, "30", newKey()).status());

        assertThat(Collections.frequency(statuses, 201)).isEqualTo(3);
        assertThat(Collections.frequency(statuses, 409)).isEqualTo(5);
        assertBalances("10", "90");
    }

    @Test
    void oppositeTransfers_doNotBlockEachOther() throws Exception {
        transfer(checking, savings, "50", newKey());

        for (int round = 0; round < 10; round++) {
            List<Integer> statuses = simultaneously(8, i -> i % 2 == 0
                    ? transfer(checking, savings, "1", newKey()).status()
                    : transfer(savings, checking, "1", newKey()).status());

            assertThat(statuses).containsOnly(201);
        }

        assertBalances("50", "50");
    }

    private Result transfer(UUID from, UUID to, String amount, UUID key) {
        EntityExchangeResult<TransferView> response =
                send(from, to, amount, key).expectBody(TransferView.class).returnResult();
        return new Result(response.getStatus().value(), response.getResponseBody().id());
    }

    private RestTestClient.ResponseSpec send(UUID from, UUID to, String amount, UUID key) {
        return client.post().uri("/accounts/{id}/transfers", from)
                .header("X-User-Id", userId.toString())
                .header("Idempotency-Key", key.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("toAccountId", to, "amount", new BigDecimal(amount)))
                .exchange();
    }

    private UUID account(UUID owner, String balance, String currency, Account.AccountStatus status) {
        return accounts.save(Account.builder()
                .userId(owner).name("Test").currency(currency).balance(new BigDecimal(balance))
                .type(Account.AccountType.CHECKING).status(status)
                .build()).getId();
    }

    private void assertBalances(String expectedChecking, String expectedSavings) {
        assertThat(balance(checking)).isEqualByComparingTo(expectedChecking);
        assertThat(balance(savings)).isEqualByComparingTo(expectedSavings);
    }

    private BigDecimal balance(UUID accountId) {
        return accounts.findById(accountId).orElseThrow().getBalance();
    }

    private static UUID newKey() {
        return UUID.randomUUID();
    }

    /** The barrier makes every thread wait for the others, so the requests really overlap. */
    private static <T> List<T> simultaneously(int times, IntFunction<T> request) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(times);
        try (ExecutorService executor = Executors.newFixedThreadPool(times)) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < times; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    barrier.await();
                    return request.apply(index);
                }));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }
}
