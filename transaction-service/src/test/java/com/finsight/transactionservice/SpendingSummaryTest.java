package com.finsight.transactionservice;

import com.finsight.transactionservice.entity.Transaction;
import com.finsight.transactionservice.entity.Transaction.TransactionCategory;
import com.finsight.transactionservice.entity.Transaction.TransactionType;
import com.finsight.transactionservice.repository.TransactionRepository;
import com.finsight.transactionservice.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static com.finsight.transactionservice.entity.Transaction.TransactionCategory.FOOD;
import static com.finsight.transactionservice.entity.Transaction.TransactionCategory.HOUSING;
import static com.finsight.transactionservice.entity.Transaction.TransactionType.EXPENSE;
import static com.finsight.transactionservice.entity.Transaction.TransactionType.INCOME;
import static org.assertj.core.api.Assertions.assertThat;

/** The total that budget-service stores as "spent". */
@IntegrationTest
class SpendingSummaryTest {

    private static final LocalDateTime JANUARY = LocalDateTime.parse("2026-01-01T00:00:00");
    private static final LocalDateTime FEBRUARY = LocalDateTime.parse("2026-02-01T00:00:00");
    private static final LocalDateTime MID_JANUARY = LocalDateTime.parse("2026-01-15T12:00:00");

    @LocalServerPort
    private int port;

    @Autowired
    private TransactionRepository transactions;

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @Test
    void countsOnlyTheRequestedCategory() {
        save(userId, accountId, EXPENSE, FOOD, "10", MID_JANUARY);
        save(userId, accountId, EXPENSE, HOUSING, "905", MID_JANUARY);

        assertThat(januarySpending(FOOD)).isEqualByComparingTo("10");
    }

    @Test
    void ignoresIncomeOtherAccountsAndOtherUsers() {
        save(userId, accountId, EXPENSE, FOOD, "10", MID_JANUARY);
        save(userId, accountId, INCOME, FOOD, "100", MID_JANUARY);
        save(userId, UUID.randomUUID(), EXPENSE, FOOD, "200", MID_JANUARY);
        save(UUID.randomUUID(), accountId, EXPENSE, FOOD, "400", MID_JANUARY);

        assertThat(januarySpending(FOOD)).isEqualByComparingTo("10");
    }

    @Test
    void includesTheStartAndExcludesTheEnd() {
        save(userId, accountId, EXPENSE, FOOD, "1", JANUARY);
        save(userId, accountId, EXPENSE, FOOD, "2", FEBRUARY.minusNanos(1_000));
        save(userId, accountId, EXPENSE, FOOD, "100", JANUARY.minusNanos(1_000));
        save(userId, accountId, EXPENSE, FOOD, "200", FEBRUARY);

        assertThat(januarySpending(FOOD)).isEqualByComparingTo("3");
    }

    @Test
    void isZeroWithoutTransactions() {
        assertThat(januarySpending(FOOD)).isEqualByComparingTo("0");
    }

    @Test
    void unknownCategory_returns400() {
        summary("PIZZA").expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail.field").isEqualTo("category");
    }

    private BigDecimal januarySpending(TransactionCategory category) {
        return summary(category.name()).expectStatus().isOk()
                .expectBody(BigDecimal.class).returnResult().getResponseBody();
    }

    private RestTestClient.ResponseSpec summary(String category) {
        return client.get()
                .uri(uri -> uri.path("/transactions/spending-summary")
                        .queryParam("accountId", accountId)
                        .queryParam("category", category)
                        .queryParam("startDate", JANUARY)
                        .queryParam("endDate", FEBRUARY)
                        .build())
                .header("X-User-Id", userId.toString())
                .exchange();
    }

    private void save(UUID user, UUID account, TransactionType type,
                      TransactionCategory category, String amount, LocalDateTime date) {
        transactions.save(Transaction.builder()
                .userId(user).accountId(account).type(type).category(category)
                .amount(new BigDecimal(amount)).currency("USD").transactionDate(date)
                .build());
    }
}
