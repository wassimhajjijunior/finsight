package com.finsight.accountservice.service;

import com.finsight.accountservice.client.BankDecision;
import com.finsight.accountservice.config.BankProperties;
import com.finsight.accountservice.dto.CreatePaymentRequest;
import com.finsight.accountservice.dto.PaymentResponse;
import com.finsight.accountservice.entity.Account;
import com.finsight.accountservice.entity.Payment;
import com.finsight.accountservice.entity.Payment.PaymentStatus;
import com.finsight.accountservice.repository.AccountRepository;
import com.finsight.accountservice.repository.PaymentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The local steps of the payment saga, each in its own transaction.
 * {@link PaymentProcessor} calls the bank between them.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    private final AccountRepository accountRepository;
    private final PaymentRepository paymentRepository;
    private final BankProperties bank;

    /** Step 1: take the money and save the payment, together or not at all. */
    @Transactional
    public PaymentResponse create(UUID userId, UUID accountId, UUID idempotencyKey,
                                  CreatePaymentRequest request) {
        Account account = accountRepository.findAllForUpdate(List.of(accountId), userId).stream()
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Account not found"));

        // Looked up after locking, so a simultaneous copy of this request is already visible
        Optional<Payment> previous =
                paymentRepository.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
        if (previous.isPresent()) {
            return replay(previous.get(), accountId, request);
        }

        if (account.getStatus() != Account.AccountStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The account must be active");
        }
        if (account.getBalance().compareTo(request.amount()) < 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Insufficient funds");
        }

        account.setBalance(account.getBalance().subtract(request.amount()));
        // Flushed now, because createdAt is only set when the row is written
        Payment payment = paymentRepository.saveAndFlush(Payment.builder()
                .userId(userId).accountId(accountId)
                .recipientIban(request.recipientIban())
                .amount(request.amount()).currency(account.getCurrency())
                .status(PaymentStatus.PENDING)
                .idempotencyKey(idempotencyKey)
                .nextAttemptAt(Instant.now())
                .build());

        log.info("Payment created: paymentId={} accountId={}", payment.getId(), accountId);
        return PaymentResponse.from(payment);
    }

    @Transactional(readOnly = true)
    public PaymentResponse get(UUID userId, UUID accountId, UUID paymentId) {
        return paymentRepository.findByIdAndAccountIdAndUserId(paymentId, accountId, userId)
                .map(PaymentResponse::from)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Payment not found"));
    }

    /**
     * Step 2a: reserve the next payment to send. The next attempt is planned before the call,
     * so if this instance stops in the middle, the payment is simply picked up again later.
     */
    @Transactional
    public Optional<Payment> claimNext() {
        Instant now = Instant.now();
        Optional<Payment> due = paymentRepository.findNextDueForUpdate(now);
        due.ifPresent(payment ->
                payment.startAttempt(now.plus(retryDelay(payment.getAttempts()))));
        return due;
    }

    /** Step 3: complete the payment, or compensate by giving the money back. */
    @Transactional
    public void settle(Payment payment, BankDecision decision) {
        boolean refused = decision.status() == BankDecision.Status.REFUSED;
        PaymentStatus status = refused ? PaymentStatus.REFUNDED : PaymentStatus.COMPLETED;

        if (paymentRepository.settle(payment.getId(), status, decision.reason()) == 0) {
            log.info("Payment already settled: paymentId={}", payment.getId());
            return;
        }
        if (refused && accountRepository.addToBalance(
                payment.getAccountId(), payment.getUserId(), payment.getAmount()) == 0) {
            throw new IllegalStateException("No account to refund for payment " + payment.getId());
        }
        log.info("Payment settled: paymentId={} status={}", payment.getId(), status);
    }

    private PaymentResponse replay(Payment previous, UUID accountId, CreatePaymentRequest request) {
        boolean sameRequest = previous.getAccountId().equals(accountId)
                && previous.getRecipientIban().equals(request.recipientIban())
                && previous.getAmount().compareTo(request.amount()) == 0;
        if (!sameRequest) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This Idempotency-Key was already used for another payment");
        }
        return PaymentResponse.from(previous);
    }

    /** Doubles after each attempt: a bank in trouble must not receive more and more requests. */
    private Duration retryDelay(int previousAttempts) {
        Duration delay = bank.retryDelay().multipliedBy(1L << Math.min(previousAttempts, 20));
        return delay.compareTo(bank.maxRetryDelay()) < 0 ? delay : bank.maxRetryDelay();
    }
}
