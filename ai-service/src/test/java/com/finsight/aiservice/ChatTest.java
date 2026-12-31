package com.finsight.aiservice;

import com.finsight.aiservice.dto.ChatRequest;
import com.finsight.aiservice.dto.ChatResponse;
import com.finsight.aiservice.service.RagService;
import com.finsight.aiservice.support.GroqStub;
import com.finsight.aiservice.support.HuggingFaceStub;
import com.finsight.aiservice.support.IntegrationTest;
import com.zaxxer.hikari.HikariDataSource;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/** What the chat does when a model is slow or down. The quality of the answers is not tested. */
@IntegrationTest
class ChatTest {

    private static final Duration SLOW = Duration.ofSeconds(2);

    @Autowired
    private RagService rag;

    @Autowired
    private GroqStub groq;

    @Autowired
    private HuggingFaceStub huggingFace;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    @Autowired
    private HikariDataSource database;

    @Autowired
    private JdbcTemplate jdbc;

    private final UUID userId = UUID.randomUUID();
    private final String sessionId = UUID.randomUUID().toString();

    @BeforeEach
    void modelsWork() {
        groq.reset();
        closeCircuits();
    }

    /** The application is shared between tests, so an open circuit would leak into the next one. */
    @AfterEach
    void closeCircuits() {
        circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @Test
    void sendsThePreviousMessagesInOrder() {
        ask("Question 1");
        ask("Question 2");
        ask("Question 3");

        assertThat(groq.prompts().getLast())
                .contains("user: Question 1\nassistant: Answer 1\nuser: Question 2\nassistant: Answer 2\n")
                .containsOnlyOnce("Question 3");
    }

    @Test
    void holdsNoDatabaseConnectionWhileTheModelAnswers() {
        groq.answerAfter(SLOW);

        CompletableFuture<ChatResponse> chat = CompletableFuture.supplyAsync(() -> ask("Hello"));
        await().until(() -> !groq.prompts().isEmpty());

        await().atMost(SLOW.dividedBy(2)).pollInterval(Duration.ofMillis(20))
                .until(() -> database.getHikariPoolMXBean().getActiveConnections() == 0);
        assertThat(chat.join().getAnswer()).isEqualTo("Answer 1");
    }

    @Test
    void modelDown_failsAndSavesNothing() {
        groq.goDown();

        assertThatThrownBy(() -> ask("Hello")).isInstanceOf(RuntimeException.class);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages WHERE user_id = ?",
                Integer.class, userId)).isZero();
    }

    @Test
    void searchDown_stillAnswersAndStopsCallingIt() {
        AtomicInteger searches = huggingFace.failAlwaysFor(sessionId);

        for (int i = 0; i < 6; i++) {
            assertThat(ask("Hello " + sessionId).getAnswer()).startsWith("Answer");
        }

        assertThat(searches).hasValue(5);
    }

    @Test
    void searchTooSlow_answersWithoutIt() {
        huggingFace.delay(sessionId, Duration.ofSeconds(10));
        long start = System.nanoTime();

        assertThat(ask("Hello " + sessionId).getAnswer()).isEqualTo("Answer 1");

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(6));
    }

    private ChatResponse ask(String message) {
        ChatRequest request = new ChatRequest();
        request.setMessage(message);
        request.setSessionId(sessionId);
        return rag.chat(userId.toString(), request);
    }
}
