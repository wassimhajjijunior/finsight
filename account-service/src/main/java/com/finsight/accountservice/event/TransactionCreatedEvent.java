package com.finsight.accountservice.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The part of transaction.created that account-service needs. Unknown fields are
 * ignored, so transaction-service can add fields without breaking this consumer.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TransactionCreatedEvent(
        String eventId,
        UUID userId,
        UUID accountId,
        TransactionType type,
        BigDecimal amount) {

    public enum TransactionType {
        INCOME, EXPENSE, TRANSFER
    }
}
