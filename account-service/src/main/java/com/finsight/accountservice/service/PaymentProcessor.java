package com.finsight.accountservice.service;

import com.finsight.accountservice.client.BankClient;
import com.finsight.accountservice.entity.Payment;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Moves the payment saga forward. Not transactional on purpose: a slow bank would
 * otherwise keep a database connection busy during every call.
 */
@Component
@RequiredArgsConstructor
public class PaymentProcessor {

    private final PaymentService paymentService;
    private final BankClient bankClient;

    @Scheduled(fixedDelayString = "${bank.poll-delay}")
    public void sendDuePayments() {
        Optional<Payment> next;
        // Checked before claiming: each claim doubles the delay before the next attempt, so
        // payments would keep waiting for minutes after the bank is back
        while (bankClient.isAvailable() && (next = paymentService.claimNext()).isPresent()) {
            Payment payment = next.get();
            bankClient.pay(payment)
                    .ifPresent(decision -> paymentService.settle(payment, decision));
        }
    }
}
