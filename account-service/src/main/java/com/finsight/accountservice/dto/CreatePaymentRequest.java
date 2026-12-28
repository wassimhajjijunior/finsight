package com.finsight.accountservice.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.math.BigDecimal;

public record CreatePaymentRequest(

        @NotNull(message = "Recipient IBAN is required")
        @Pattern(regexp = "[A-Z]{2}\\d{2}[A-Z0-9]{11,30}",
                message = "Recipient IBAN must be written without spaces, in capital letters")
        String recipientIban,

        @NotNull(message = "Amount is required")
        @DecimalMin(value = "0.01", message = "Amount must be greater than 0")
        @Digits(integer = 15, fraction = 2, message = "Amount can have two decimals at most")
        BigDecimal amount) {
}
