package com.finsight.budgetservice.consumer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finsight.budgetservice.event.TransactionCreatedEvent;
import com.finsight.budgetservice.service.BudgetService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class TransactionEventConsumer {

    private final BudgetService budgetService;
    private final ObjectMapper objectMapper;

    /**
     * No processed_events check here: recalculating twice gives the same total,
     * and alertSent stops a second alert, so duplicates are already harmless.
     */
    @KafkaListener(topics = "transaction.created", groupId = "budget-service-group")
    public void onTransactionCreated(String payload) throws JsonProcessingException {
        TransactionCreatedEvent event =
                objectMapper.readValue(payload, TransactionCreatedEvent.class);

        if (!"EXPENSE".equals(event.type())) {
            return;
        }

        budgetService.recalculateAffectedBudgets(
                event.userId(), event.accountId(), event.category(),
                event.transactionDate().toLocalDate());
    }
}
