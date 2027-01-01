package com.finsight.notificationservice.support;

import java.util.Map;

public final class Events {

    private Events() {
    }

    public static String transactionCreated(String eventId, String userId) {
        return Contracts.event("transaction.created", Map.of("eventId", eventId, "userId", userId));
    }

    public static String budgetThresholdExceeded(String eventId, String userId, String budgetId) {
        return Contracts.event("budget.threshold.exceeded",
                Map.of("eventId", eventId, "userId", userId, "budgetId", budgetId));
    }
}
