package com.finsight.accountservice.controller;

import com.finsight.accountservice.dto.CreateTransferRequest;
import com.finsight.accountservice.dto.TransferResponse;
import com.finsight.accountservice.service.TransferService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class TransferController {

    private final TransferService transferService;

    /**
     * The client creates the Idempotency-Key and sends the same one when it retries.
     * A retry returns the first transfer instead of moving the money again.
     */
    @PostMapping("/accounts/{accountId}/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    public TransferResponse transfer(
            @PathVariable("accountId") UUID accountId,
            @RequestHeader("X-User-Id") UUID userId,
            @RequestHeader("Idempotency-Key") UUID idempotencyKey,
            @Valid @RequestBody CreateTransferRequest request) {

        return transferService.transfer(userId, accountId, idempotencyKey, request);
    }
}
