package com.finsight.accountservice.dto;

import com.finsight.accountservice.entity.Payment;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

public record PaymentResponse(
        UUID id,
        UUID accountId,
        String recipientIban,
        BigDecimal amount,
        String currency,
        Payment.PaymentStatus status,
        String refusalReason,
        LocalDateTime createdAt) {

    public static PaymentResponse from(Payment payment) {
        return new PaymentResponse(payment.getId(), payment.getAccountId(),
                payment.getRecipientIban(), payment.getAmount(), payment.getCurrency(),
                payment.getStatus(), payment.getRefusalReason(), payment.getCreatedAt());
    }
}
