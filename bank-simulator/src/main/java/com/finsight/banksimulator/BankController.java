package com.finsight.banksimulator;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class BankController {

    private final BankService bankService;

    @PostMapping("/payments")
    public Decision pay(@RequestHeader("Idempotency-Key") UUID key,
                        @RequestBody PaymentOrder order) throws InterruptedException {
        return bankService.pay(key, order);
    }
}
