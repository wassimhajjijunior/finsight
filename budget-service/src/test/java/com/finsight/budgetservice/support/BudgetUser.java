package com.finsight.budgetservice.support;

import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

/** A new user with one account, calling the budget API over HTTP. */
public class BudgetUser {

    public record BudgetView(UUID id, BigDecimal spentAmount, boolean alertSent) {
    }

    public final UUID id = UUID.randomUUID();
    public final UUID accountId = UUID.randomUUID();
    private final RestTestClient client;

    public BudgetUser(int port) {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    /** FOOD budget of 100 for January 2026, with an alert at 80%. */
    public RestTestClient.ResponseSpec createBudget() {
        return client.post().uri("/budgets")
                .header("X-User-Id", id.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("accountId", accountId, "name", "Groceries", "category", "FOOD",
                        "amountLimit", 100, "currency", "USD", "period", "MONTHLY",
                        "periodStart", "2026-01-01", "periodEnd", "2026-01-31",
                        "alertThreshold", 80))
                .exchange();
    }

    public UUID createdBudget() {
        return view(createBudget().expectStatus().isCreated()).id();
    }

    public RestTestClient.ResponseSpec refresh(UUID budgetId) {
        return client.post().uri("/budgets/{id}/refresh", budgetId)
                .header("X-User-Id", id.toString())
                .exchange();
    }

    public BudgetView read(UUID budgetId) {
        return view(client.get().uri("/budgets/{id}", budgetId)
                .header("X-User-Id", id.toString())
                .exchange().expectStatus().isOk());
    }

    /** A transaction.created event for this user, on 15 January. */
    public String transactionEvent(String type) {
        return """
                {"eventId": "%s", "userId": "%s", "accountId": "%s", "type": "%s",
                 "category": "FOOD", "amount": 1, "transactionDate": "2026-01-15T12:00:00"}
                """.formatted(UUID.randomUUID(), id, accountId, type);
    }

    private BudgetView view(RestTestClient.ResponseSpec response) {
        return response.expectBody(BudgetView.class).returnResult().getResponseBody();
    }
}
