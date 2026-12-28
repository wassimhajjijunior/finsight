package com.finsight.budgetservice;

import com.finsight.budgetservice.support.BudgetUser;
import com.finsight.budgetservice.support.IntegrationTest;
import com.finsight.budgetservice.support.TransactionServiceStub;
import com.finsight.budgetservice.support.TransactionServiceStub.Reply;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.util.UUID;

import static com.finsight.budgetservice.support.TransactionServiceStub.Reply.spent;
import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
class TransactionServiceOutageTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TransactionServiceStub transactionService;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    private BudgetUser user;
    private UUID budget;

    @BeforeEach
    void budgetWith40SpentThenOutage() {
        closeCircuits();
        user = new BudgetUser(port);
        transactionService.reply(user.accountId, spent("40"));
        budget = user.createdBudget();
        transactionService.reply(user.accountId, Reply.unavailable());
    }

    /** The application is shared between tests, so an open circuit would leak into the next one. */
    @AfterEach
    void closeCircuits() {
        circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @Test
    void keepsTheLastKnownAmount() {
        user.refresh(budget).expectStatus().isEqualTo(503);

        assertThat(user.read(budget).spentAmount()).isEqualByComparingTo("40");
    }

    @Test
    void stopsCallingAfterRepeatedFailures() {
        for (int i = 0; i < 5; i++) {
            user.refresh(budget).expectStatus().isEqualTo(503);
        }
        int callsBefore = transactionService.requests(user.accountId).size();

        user.refresh(budget).expectStatus().isEqualTo(503);

        assertThat(transactionService.requests(user.accountId)).hasSize(callsBefore);
    }
}
