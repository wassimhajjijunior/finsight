package com.finsight.accountservice.dto;

import com.finsight.accountservice.entity.Transfer;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public record TransferResponse(
        UUID id,
        UUID fromAccountId,
        UUID toAccountId,
        BigDecimal amount,
        String currency,
        LocalDateTime createdAt) {

    public static TransferResponse from(Transfer transfer) {
        return new TransferResponse(transfer.getId(), transfer.getFromAccountId(),
                transfer.getToAccountId(), transfer.getAmount(), transfer.getCurrency(),
                transfer.getCreatedAt());
    }
}
