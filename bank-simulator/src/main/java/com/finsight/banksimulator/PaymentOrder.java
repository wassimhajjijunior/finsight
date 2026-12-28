package com.finsight.banksimulator;

import java.math.BigDecimal;

public record PaymentOrder(String recipientIban, BigDecimal amount, String currency) {
}
