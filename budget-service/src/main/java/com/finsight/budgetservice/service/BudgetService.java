package com.finsight.budgetservice.service;

import com.finsight.budgetservice.client.TransactionClient;
import com.finsight.budgetservice.dto.BudgetResponse;
import com.finsight.budgetservice.dto.CreateBudgetRequest;
import com.finsight.budgetservice.entity.Budget;
import com.finsight.budgetservice.entity.OutboxEvent;
import com.finsight.budgetservice.repository.BudgetRepository;
import com.finsight.budgetservice.repository.OutboxEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class BudgetService {

    private final BudgetRepository budgetRepository;
    private final TransactionClient transactionClient;

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    @Transactional
    public BudgetResponse createBudget(UUID userId,
                                       CreateBudgetRequest request) {

        Budget budget = Budget.builder()
                .userId(userId)
                .accountId(request.getAccountId())
                .name(request.getName())
                .category(request.getCategory())
                .amountLimit(request.getAmountLimit())
                .spentAmount(BigDecimal.ZERO)
                .currency(request.getCurrency().toUpperCase())
                .period(request.getPeriod())
                .periodStart(request.getPeriodStart())
                .periodEnd(request.getPeriodEnd())
                .alertThreshold(request.getAlertThreshold())
                .alertSent(false)
                .build();

        try {
            budget = budgetRepository.saveAndFlush(budget);
        } catch (DataIntegrityViolationException e) {
            if (e.getCause() instanceof ConstraintViolationException violation
                    && violation.getKind() == ConstraintViolationException.ConstraintKind.UNIQUE) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "A budget already exists for this account, category and period");
            }
            throw e;
        }

        // The period may already contain transactions
        recalculateSpending(budget);

        log.info("Budget created: budgetId={} userId={} category={}",
                budget.getId(), userId, budget.getCategory());

        return toResponse(budget);
    }

    @Transactional(readOnly = true)
    public List<BudgetResponse> getUserBudgets(UUID userId) {
        return budgetRepository
                .findByUserIdOrderByCreatedAtDesc(userId)
                .stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public BudgetResponse getBudget(UUID budgetId, UUID userId) {
        return budgetRepository
                .findByIdAndUserId(budgetId, userId)
                .map(this::toResponse)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Budget not found"));
    }

    /**
     * Recalculate one budget on demand. Budgets normally update themselves
     * through {@link #recalculateAffectedBudgets}; this is the manual repair.
     */
    @Transactional
    public BudgetResponse refreshBudgetSpending(
            UUID budgetId, UUID userId) {

        Budget budget = budgetRepository
                .findByIdAndUserIdForUpdate(budgetId, userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Budget not found"));

        recalculateSpending(budget);
        return toResponse(budget);
    }

    /**
     * Update every budget that a new transaction counts towards.
     * Called for each transaction.created event.
     */
    @Transactional
    public void recalculateAffectedBudgets(UUID userId, UUID accountId,
                                           Budget.BudgetCategory category,
                                           LocalDate transactionDate) {
        budgetRepository
                .findActiveBudgetsForUpdate(userId, accountId, category, transactionDate)
                .forEach(this::recalculateSpending);
    }

    /**
     * Replace the spent amount with the total computed by transaction-service.
     *
     * Replacing, rather than adding the new amount, makes a repeated or
     * out-of-order event harmless: the result is the same total.
     *
     * If the call fails, the exception rolls the transaction back and the
     * budget keeps its last known value.
     */
    private void recalculateSpending(Budget budget) {
        BigDecimal spent = transactionClient.getCategorySpending(
                budget.getUserId().toString(),
                budget.getAccountId(),
                budget.getCategory().name(),
                budget.getPeriodStart().atStartOfDay(),
                // Exclusive end, so the whole last day counts
                budget.getPeriodEnd().plusDays(1).atStartOfDay()
        );

        budget.setSpentAmount(spent);

        // isThresholdExceeded() is false once the alert was sent
        if (budget.isThresholdExceeded()) {
            publishThresholdAlert(budget);
            budget.setAlertSent(true);
        }

        log.info("Budget recalculated: budgetId={} spent={} limit={}",
                budget.getId(), spent, budget.getAmountLimit());
    }

    /**
     * Publish budget.threshold.exceeded event to Kafka.
     * Notification-service consumes this and sends an alert.
     */
    private void publishThresholdAlert(Budget budget) {
        try {
            Map<String, Object> eventData = Map.ofEntries(
                    Map.entry("eventId", UUID.randomUUID().toString()),
                    Map.entry("eventType", "budget.threshold.exceeded"),
                    Map.entry("budgetId", budget.getId().toString()),
                    Map.entry("userId", budget.getUserId().toString()),
                    Map.entry("budgetName", budget.getName()),
                    Map.entry("category", budget.getCategory().name()),
                    Map.entry("amountLimit", budget.getAmountLimit()),
                    Map.entry("spentAmount", budget.getSpentAmount()),
                    Map.entry("spentPercentage", budget.getSpentPercentage()),
                    Map.entry("alertThreshold", budget.getAlertThreshold()),
                    Map.entry("currency", budget.getCurrency()),
                    Map.entry("occurredAt", LocalDateTime.now().toString())
            );

            OutboxEvent outboxEvent = OutboxEvent.builder()
                    .aggregateId(budget.getId().toString())
                    .aggregateType("Budget")
                    .eventType("budget.threshold.exceeded")
                    .payload(objectMapper.writeValueAsString(eventData))
                    .published(false)
                    .build();

            outboxEventRepository.save(outboxEvent);

            log.info("Outbox event saved: budget.threshold.exceeded " +
                    "budgetId={}", budget.getId());

        }catch (Exception e) {
            throw new RuntimeException(
                    "Failed to write budget alert to outbox", e);
        }

    }

    private BudgetResponse toResponse(Budget b) {
        BigDecimal remaining = b.getAmountLimit()
                .subtract(b.getSpentAmount());

        return BudgetResponse.builder()
                .id(b.getId())
                .userId(b.getUserId())
                .accountId(b.getAccountId())
                .name(b.getName())
                .category(b.getCategory())
                .amountLimit(b.getAmountLimit())
                .spentAmount(b.getSpentAmount())
                .remainingAmount(remaining)
                .spentPercentage(b.getSpentPercentage())
                .currency(b.getCurrency())
                .period(b.getPeriod())
                .periodStart(b.getPeriodStart())
                .periodEnd(b.getPeriodEnd())
                .alertThreshold(b.getAlertThreshold())
                .alertSent(b.isAlertSent())
                .createdAt(b.getCreatedAt())
                .build();
    }
}