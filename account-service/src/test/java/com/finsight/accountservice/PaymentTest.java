package com.finsight.accountservice;

import com.finsight.accountservice.client.BankDecision;
import com.finsight.accountservice.entity.Account;
import com.finsight.accountservice.entity.Payment;
import com.finsight.accountservice.entity.Payment.PaymentStatus;
import com.finsight.accountservice.repository.AccountRepository;
import com.finsight.accountservice.repository.PaymentRepository;
import com.finsight.accountservice.service.PaymentProcessor;
import com.finsight.accountservice.service.PaymentService;
import com.finsight.accountservice.support.BankStub;
import com.finsight.accountservice.support.BankStub.Answer;
import com.finsight.accountservice.support.IntegrationTest;
import com.finsight.accountservice.support.Simultaneously;
import com.jayway.jsonpath.JsonPath;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** A payment to another bank: take the money, ask the bank, give it back if it refuses. */
@IntegrationTest
class PaymentTest {

    private static final Duration SOON = Duration.ofSeconds(20);
    private static final Duration TOO_LATE = Duration.ofMillis(1500);

    private record PaymentView(UUID id, PaymentStatus status, String refusalReason,
                               LocalDateTime createdAt) {
    }

    private record Result(int status, UUID paymentId) {
    }

    @LocalServerPort
    private int port;

    @Autowired
    private AccountRepository accounts;

    @Autowired
    private PaymentRepository payments;

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private PaymentProcessor paymentProcessor;

    @Autowired
    private BankStub bank;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    private final UUID userId = UUID.randomUUID();
    private final String recipient = newIban();
    private RestTestClient client;
    private UUID accountId;
    private CircuitBreaker bankCircuit;

    @BeforeEach
    void accountHas100AndTheBankAccepts() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
        accountId = account(userId, "100", Account.AccountStatus.ACTIVE);
        bank.answer(recipient, Answer.accepted());
        bankCircuit = circuitBreakers.circuitBreaker("bank");
        bankCircuit.reset();
    }

    @Test
    void takesTheMoneyThenCompletesOnceTheBankAccepts() {
        bank.answer(recipient, Answer.accepted().after(Duration.ofMillis(300)));

        PaymentView payment = send(accountId, recipient, "30.25", newKey())
                .expectStatus().isAccepted()
                .expectBody(PaymentView.class).returnResult().getResponseBody();

        assertThat(payment.status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(payment.createdAt()).isNotNull();
        assertBalance("69.75");

        awaitStatus(payment.id(), PaymentStatus.COMPLETED);
        assertBalance("69.75");
        assertThat(bank.requests(recipient)).singleElement().satisfies(request -> {
            assertThat(request.idempotencyKey()).isEqualTo(payment.id().toString());
            assertThat((Double) JsonPath.read(request.body(), "$.amount")).isEqualTo(30.25);
            assertThat((String) JsonPath.read(request.body(), "$.currency")).isEqualTo("USD");
        });
    }

    @Test
    void givesTheMoneyBackWhenTheBankRefuses() {
        bank.answer(recipient, Answer.refused("Account closed"));

        UUID payment = pay(recipient, "30", newKey()).paymentId();

        awaitStatus(payment, PaymentStatus.REFUNDED);
        assertThat(get(payment).refusalReason()).isEqualTo("Account closed");
        assertBalance("100");
    }

    @Test
    void lateAnswer_isAskedAgainWithTheSameKey() {
        bank.answer(recipient, Answer.accepted().after(TOO_LATE), Answer.accepted());

        UUID payment = pay(recipient, "30", newKey()).paymentId();

        awaitStatus(payment, PaymentStatus.COMPLETED);
        assertBalance("70");
        assertThat(bank.requests(recipient)).hasSize(2)
                .allSatisfy(request -> assertThat(request.idempotencyKey())
                        .isEqualTo(payment.toString()));
    }

    /** The bank may have paid in every one of these cases, so a refund could pay twice. */
    @Test
    void neverRefundsWithoutADecisionFromTheBank() {
        record Unclear(String recipient, UUID accountId, UUID paymentId) {
        }
        List<Unclear> unclear = Stream.of(
                Answer.of(500, ""),
                Answer.of(503, "{\"status\": \"REFUSED\"}"),
                Answer.of(400, "{\"message\": \"Bad request\"}"),
                Answer.of(200, ""),
                Answer.of(200, "{}"),
                Answer.of(200, "not json"),
                Answer.of(200, "{\"status\": \"IN_REVIEW\"}")
        ).map(answer -> {
            String iban = newIban();
            UUID account = account(userId, "100", Account.AccountStatus.ACTIVE);
            bank.answer(iban, answer);
            return new Unclear(iban, account, pay(account, iban, "30", newKey()).paymentId());
        }).toList();

        assertThat(unclear).allSatisfy(payment -> {
            await().atMost(SOON).until(() -> bank.requests(payment.recipient()).size() >= 2);
            assertThat(status(payment.paymentId())).isEqualTo(PaymentStatus.PENDING);
            assertThat(balance(payment.accountId())).isEqualByComparingTo("70");
        });

        unclear.forEach(payment -> bank.answer(payment.recipient(), Answer.accepted()));
        unclear.forEach(payment -> awaitStatus(payment.paymentId(), PaymentStatus.COMPLETED));
    }

    @Test
    void bankDown_paymentsWaitWithoutUsingTheirAttempts() {
        List<Payment> due = duePayments(12, Answer.of(503, ""));

        await().atMost(SOON).pollInterval(Duration.ofMillis(20))
                .until(() -> bankCircuit.getState() == CircuitBreaker.State.OPEN);
        due.forEach(payment -> bank.answer(payment.getRecipientIban(), Answer.accepted()));

        due.forEach(payment -> awaitStatus(payment.getId(), PaymentStatus.COMPLETED));
        assertThat(due).allSatisfy(payment ->
                assertThat(payments.findById(payment.getId()).orElseThrow().getAttempts())
                        .isEqualTo(bank.requests(payment.getRecipientIban()).size()));
    }

    @Test
    void paymentsThatTheBankCannotRead_doNotStopTheOthers() {
        List<Payment> unreadable = duePayments(10, Answer.of(400, ""));

        assertThat(unreadable).allSatisfy(payment -> await().atMost(SOON)
                .until(() -> !bank.requests(payment.getRecipientIban()).isEmpty()));

        assertThat(bankCircuit.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        unreadable.forEach(payment -> bank.answer(payment.getRecipientIban(), Answer.accepted()));
        unreadable.forEach(payment -> awaitStatus(payment.getId(), PaymentStatus.COMPLETED));
    }

    @Test
    void sameDecisionSeveralTimes_refundsOnce() throws Exception {
        Payment payment = savedPayment(recipient, Instant.now().plus(Duration.ofHours(1)));

        Simultaneously.run(8, i -> {
            paymentService.settle(payment, new BankDecision(BankDecision.Status.REFUSED, "No"));
            return null;
        });

        assertThat(status(payment.getId())).isEqualTo(PaymentStatus.REFUNDED);
        assertBalance("110");
    }

    @Test
    void simultaneousWorkers_sendEachPaymentOnce() throws Exception {
        List<Payment> due = duePayments(8, Answer.accepted().after(Duration.ofMillis(100)));

        Simultaneously.run(4, i -> {
            paymentProcessor.sendDuePayments();
            return null;
        });

        due.forEach(payment -> awaitStatus(payment.getId(), PaymentStatus.COMPLETED));
        assertThat(due).allSatisfy(payment ->
                assertThat(bank.requests(payment.getRecipientIban())).hasSize(1));
    }

    @Test
    void repeatedRequest_takesTheMoneyOnce() throws Exception {
        UUID key = newKey();

        List<Result> results = Simultaneously.run(8, i -> pay(recipient, "60", key));

        assertThat(results).hasSize(8).containsOnly(results.getFirst());
        assertThat(results.getFirst().status()).isEqualTo(202);
        assertThat(pay(recipient, "61", key).status()).isEqualTo(409);
        assertThat(pay(newIban(), "60", key).status()).isEqualTo(409);
        assertBalance("40");
    }

    @Test
    void simultaneousPayments_cannotSpendTheSameMoney() throws Exception {
        List<Integer> statuses =
                Simultaneously.run(8, i -> pay(recipient, "30", newKey()).status());

        assertThat(Collections.frequency(statuses, 202)).isEqualTo(3);
        assertThat(Collections.frequency(statuses, 409)).isEqualTo(5);
        assertBalance("10");
    }

    @Test
    void anotherUsersAccountAndPaymentsAreHidden() {
        UUID strangersAccount = account(UUID.randomUUID(), "500", Account.AccountStatus.ACTIVE);
        UUID payment = pay(recipient, "10", newKey()).paymentId();

        assertThat(pay(strangersAccount, recipient, "10", newKey()).status()).isEqualTo(404);
        assertThat(balance(strangersAccount)).isEqualByComparingTo("500");
        client.get().uri("/accounts/{account}/payments/{id}", accountId, payment)
                .header("X-User-Id", UUID.randomUUID().toString())
                .exchange().expectStatus().isNotFound();
    }

    @Test
    void refusesInvalidPayments() {
        UUID frozen = account(userId, "100", Account.AccountStatus.FROZEN);

        assertThat(pay(frozen, recipient, "10", newKey()).status()).isEqualTo(409);
        assertThat(pay(recipient, "100.01", newKey()).status()).isEqualTo(409);
        assertThat(pay(recipient, "-10", newKey()).status()).isEqualTo(400);
        assertThat(pay(recipient, "0.001", newKey()).status()).isEqualTo(400);
        assertThat(pay("not an iban", "10", newKey()).status()).isEqualTo(400);

        assertBalance("100");
    }

    private Result pay(String iban, String amount, UUID key) {
        return pay(accountId, iban, amount, key);
    }

    private Result pay(UUID from, String iban, String amount, UUID key) {
        EntityExchangeResult<PaymentView> response =
                send(from, iban, amount, key).expectBody(PaymentView.class).returnResult();
        return new Result(response.getStatus().value(), response.getResponseBody().id());
    }

    private RestTestClient.ResponseSpec send(UUID from, String iban, String amount, UUID key) {
        return client.post().uri("/accounts/{id}/payments", from)
                .header("X-User-Id", userId.toString())
                .header("Idempotency-Key", key.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("recipientIban", iban, "amount", new BigDecimal(amount)))
                .exchange();
    }

    private PaymentView get(UUID paymentId) {
        return client.get().uri("/accounts/{account}/payments/{id}", accountId, paymentId)
                .header("X-User-Id", userId.toString())
                .exchange().expectStatus().isOk()
                .expectBody(PaymentView.class).returnResult().getResponseBody();
    }

    private List<Payment> duePayments(int count, Answer answer) {
        List<String> recipients = Stream.generate(PaymentTest::newIban).limit(count).toList();
        recipients.forEach(iban -> bank.answer(iban, answer));
        return payments.saveAll(recipients.stream()
                .map(iban -> payment(iban, Instant.now())).toList());
    }

    private Payment savedPayment(String iban, Instant nextAttemptAt) {
        return payments.save(payment(iban, nextAttemptAt));
    }

    private Payment payment(String iban, Instant nextAttemptAt) {
        return Payment.builder()
                .userId(userId).accountId(accountId).recipientIban(iban)
                .amount(BigDecimal.TEN).currency("USD").status(PaymentStatus.PENDING)
                .idempotencyKey(newKey()).nextAttemptAt(nextAttemptAt)
                .build();
    }

    private UUID account(UUID owner, String balance, Account.AccountStatus status) {
        return accounts.save(Account.builder()
                .userId(owner).name("Test").currency("USD").balance(new BigDecimal(balance))
                .type(Account.AccountType.CHECKING).status(status)
                .build()).getId();
    }

    private void awaitStatus(UUID paymentId, PaymentStatus expected) {
        await().atMost(SOON).untilAsserted(() -> assertThat(status(paymentId)).isEqualTo(expected));
    }

    private PaymentStatus status(UUID paymentId) {
        return payments.findById(paymentId).orElseThrow().getStatus();
    }

    private void assertBalance(String expected) {
        assertThat(balance(accountId)).isEqualByComparingTo(expected);
    }

    private BigDecimal balance(UUID account) {
        return accounts.findById(account).orElseThrow().getBalance();
    }

    private static UUID newKey() {
        return UUID.randomUUID();
    }

    private static String newIban() {
        return "FR76" + ThreadLocalRandom.current().nextLong(1_000_000_000_000_000L, Long.MAX_VALUE);
    }
}
