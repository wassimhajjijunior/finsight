package com.finsight.accountservice.service;

import com.finsight.accountservice.event.TransactionCreatedEvent;
import com.finsight.accountservice.repository.AccountRepository;
import com.finsight.accountservice.repository.ProcessedEvents;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

@Slf4j
@Service
@RequiredArgsConstructor
public class BalanceService {

    private final AccountRepository accountRepository;
    private final ProcessedEvents processedEvents;

    /**
     * Add a transaction to its account's balance, once per event.
     *
     * The balance may become negative: the transaction already happened, so
     * refusing the event would only make the balance wrong.
     */
    @Transactional
    public void apply(TransactionCreatedEvent event) {
        BigDecimal change = switch (event.type()) {
            case INCOME -> event.amount();
            case EXPENSE -> event.amount().negate();
            // A transfer names one account and no direction, so its effect is unknown
            case TRANSFER -> null;
        };
        if (change == null) {
            log.warn("Transfer not added to a balance: eventId={}", event.eventId());
            return;
        }

        if (!processedEvents.markProcessed(event.eventId())) {
            log.info("Duplicate event skipped: eventId={}", event.eventId());
            return;
        }

        int updated = accountRepository.addToBalance(event.accountId(), event.userId(), change);
        if (updated == 0) {
            // Retrying cannot help, so this goes straight to the dead-letter topic
            throw new IllegalArgumentException("Unknown account " + event.accountId());
        }

        log.info("Balance updated: accountId={} eventId={}", event.accountId(), event.eventId());
    }
}
