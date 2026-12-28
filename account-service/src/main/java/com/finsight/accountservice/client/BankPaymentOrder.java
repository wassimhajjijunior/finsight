package com.finsight.accountservice.client;

import java.math.BigDecimal;

public record BankPaymentOrder(String recipientIban, BigDecimal amount, String currency) {
}
