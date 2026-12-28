package com.finsight.accountservice.controller;

import com.finsight.accountservice.dto.CreatePaymentRequest;
import com.finsight.accountservice.dto.PaymentResponse;
import com.finsight.accountservice.service.PaymentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/accounts/{accountId}/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;

    /** 202, because the bank has not decided yet. The client follows the payment with GET. */
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public PaymentResponse create(
            @PathVariable("accountId") UUID accountId,
            @RequestHeader("X-User-Id") UUID userId,
            @RequestHeader("Idempotency-Key") UUID idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request) {

        return paymentService.create(userId, accountId, idempotencyKey, request);
    }

    @GetMapping("/{paymentId}")
    public PaymentResponse get(
            @PathVariable("accountId") UUID accountId,
            @PathVariable("paymentId") UUID paymentId,
            @RequestHeader("X-User-Id") UUID userId) {

        return paymentService.get(userId, accountId, paymentId);
    }
}
