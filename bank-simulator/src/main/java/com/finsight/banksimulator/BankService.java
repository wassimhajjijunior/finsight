package com.finsight.banksimulator;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The end of the recipient's IBAN chooses what happens, like Stripe's test cards.
 * Decisions are kept in memory: after a restart, the bank has forgotten every payment.
 */
@Slf4j
@Service
public class BankService {

    private static final String REFUSED = "0002";
    /** The bank pays, but its first answer comes too late. */
    private static final String LATE_ANSWER = "0003";
    /** The first request fails and nothing is paid. */
    private static final String UNAVAILABLE_ONCE = "0004";

    private final Duration lateAnswer;
    private final Map<UUID, Decision> decisions = new ConcurrentHashMap<>();
    private final Set<UUID> failedOnce = ConcurrentHashMap.newKeySet();

    public BankService(@Value("${bank.late-answer}") Duration lateAnswer) {
        this.lateAnswer = lateAnswer;
    }

    public Decision pay(UUID key, PaymentOrder order) throws InterruptedException {
        Decision known = decisions.get(key);
        if (known != null) {
            log.info("Payment {} was already decided: {}", key, known.status());
            return known;
        }

        String iban = order.recipientIban();
        if (iban.endsWith(UNAVAILABLE_ONCE) && failedOnce.add(key)) {
            log.info("Payment {}: simulated outage", key);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }

        Decision decision = iban.endsWith(REFUSED)
                ? new Decision(Decision.Status.REFUSED, "Recipient account is closed")
                : new Decision(Decision.Status.ACCEPTED, null);
        decisions.put(key, decision);
        log.info("Payment {} of {} {}: {}", key, order.amount(), order.currency(), decision.status());

        if (iban.endsWith(LATE_ANSWER)) {
            Thread.sleep(lateAnswer);
        }
        return decision;
    }
}
