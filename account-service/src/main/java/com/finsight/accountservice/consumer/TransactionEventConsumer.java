package com.finsight.accountservice.consumer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finsight.accountservice.event.TransactionCreatedEvent;
import com.finsight.accountservice.service.BalanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class TransactionEventConsumer {

    private final BalanceService balanceService;
    private final ObjectMapper objectMapper;

    @KafkaListener(topics = "transaction.created", groupId = "account-service-group")
    public void onTransactionCreated(String payload) throws JsonProcessingException {
        balanceService.apply(objectMapper.readValue(payload, TransactionCreatedEvent.class));
    }
}
