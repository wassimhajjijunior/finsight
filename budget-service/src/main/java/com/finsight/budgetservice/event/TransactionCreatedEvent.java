package com.finsight.budgetservice.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.finsight.budgetservice.entity.Budget;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * The part of transaction.created that budget-service needs. Unknown fields are
 * ignored, so transaction-service can add fields without breaking this consumer.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TransactionCreatedEvent(
        UUID userId,
        UUID accountId,
        String type,
        Budget.BudgetCategory category,
        LocalDateTime transactionDate) {
}
