package com.finsight.notificationservice.support;

/** Events with the fields that the other services publish. */
public final class Events {

    private Events() {
    }

    public static String transactionCreated(String eventId, String userId) {
        return """
                {"eventId": "%s", "eventType": "transaction.created", "userId": "%s",
                 "type": "EXPENSE", "category": "FOOD", "amount": 12.5, "currency": "USD",
                 "merchant": "Market", "transactionDate": "2026-01-15T12:00:00"}
                """.formatted(eventId, userId);
    }

    public static String budgetThresholdExceeded(String eventId, String userId, String budgetId) {
        return """
                {"eventId": "%s", "eventType": "budget.threshold.exceeded", "budgetId": "%s",
                 "userId": "%s", "budgetName": "Groceries", "category": "FOOD",
                 "amountLimit": 100, "spentAmount": 85, "spentPercentage": 85.0,
                 "alertThreshold": 80, "currency": "USD"}
                """.formatted(eventId, budgetId, userId);
    }
}
