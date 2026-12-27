package com.finsight.budgetservice.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

// No fallback on purpose: a made-up amount (0 spent) would be stored and shown as real.
// When the call fails, the budget keeps its last known value.
@FeignClient(name = "transaction-service")
public interface TransactionClient {

    // Get total spending for a category in a date range
    // Used by budget-service to calculate how much has been spent
    // against a budget. startDate is inclusive, endDate is exclusive.
    @GetMapping("/transactions/spending-summary")
    BigDecimal getCategorySpending(
            @RequestHeader("X-User-Id") String userId,
            @RequestParam(name = "accountId") UUID accountId,
            @RequestParam(name = "category") String category,
            // Without the explicit ISO format, Feign uses the JVM's locale and drops the seconds
            @RequestParam(name = "startDate") @DateTimeFormat(iso = ISO.DATE_TIME) LocalDateTime startDate,
            @RequestParam(name = "endDate") @DateTimeFormat(iso = ISO.DATE_TIME) LocalDateTime endDate
    );
}