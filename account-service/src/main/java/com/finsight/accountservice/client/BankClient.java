package com.finsight.accountservice.client;

import com.finsight.accountservice.entity.Payment;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Optional;

@Slf4j
@Component
@RequiredArgsConstructor
public class BankClient {

    private final RestClient bankRestClient;

    /**
     * Only an answer that says ACCEPTED or REFUSED is a decision. After a timeout, an HTTP
     * error or an unreadable answer, the bank may or may not have paid: the result is empty,
     * and the same payment must be sent again. Its ID is the idempotency key, so the bank
     * pays once.
     */
    public Optional<BankDecision> pay(Payment payment) {
        try {
            BankDecision decision = bankRestClient.post().uri("/payments")
                    .header("Idempotency-Key", payment.getId().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new BankPaymentOrder(payment.getRecipientIban(),
                            payment.getAmount(), payment.getCurrency()))
                    .retrieve()
                    .body(BankDecision.class);
            if (decision != null && decision.status() != null) {
                return Optional.of(decision);
            }
            log.warn("No decision from the bank for payment {}: answer without a status", payment.getId());
        } catch (RestClientException e) {
            log.warn("No decision from the bank for payment {}: {}", payment.getId(), e.getMessage());
        }
        return Optional.empty();
    }
}
