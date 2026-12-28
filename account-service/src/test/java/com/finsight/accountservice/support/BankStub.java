package com.finsight.accountservice.support;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/**
 * Stands in for the bank over real HTTP, so timeouts and unreadable answers are real too.
 *
 * Answers are configured per recipient, so tests do not affect each other.
 */
public class BankStub implements AutoCloseable {

    public record Request(String idempotencyKey, String body) {
    }

    public record Answer(int status, String body, Duration delay) {

        public static Answer accepted() {
            return of(200, "{\"status\": \"ACCEPTED\"}");
        }

        public static Answer refused(String reason) {
            return of(200, "{\"status\": \"REFUSED\", \"reason\": \"" + reason + "\"}");
        }

        public static Answer of(int status, String body) {
            return new Answer(status, body, Duration.ZERO);
        }

        public Answer after(Duration delay) {
            return new Answer(status, body, delay);
        }
    }

    private final HttpServer server;
    private final Map<String, Deque<Answer>> answers = new ConcurrentHashMap<>();
    private final Map<String, List<Request>> requests = new ConcurrentHashMap<>();

    public BankStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/payments", this::handle);
        server.start();
    }

    public String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** Give these answers in order. The last one repeats. */
    public void answer(String recipientIban, Answer... next) {
        answers.put(recipientIban, new ArrayDeque<>(List.of(next)));
    }

    public List<Request> requests(String recipientIban) {
        return requests.getOrDefault(recipientIban, List.of());
    }

    private void handle(HttpExchange exchange) throws IOException {
        String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String recipientIban = JsonPath.read(request, "$.recipientIban");
        Answer answer = nextAnswer(recipientIban);
        requests.computeIfAbsent(recipientIban, iban -> new CopyOnWriteArrayList<>())
                .add(new Request(exchange.getRequestHeaders().getFirst("Idempotency-Key"), request));

        try {
            Thread.sleep(answer.delay());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(answer.status(), body.length == 0 ? -1 : body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private Answer nextAnswer(String recipientIban) {
        Deque<Answer> queue = answers.get(recipientIban);
        synchronized (queue) {
            return queue.size() > 1 ? queue.poll() : queue.peek();
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
