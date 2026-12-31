package com.finsight.transactionservice.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stands in for account-service over real HTTP. A mocked Feign client would skip the
 * timeouts and the circuit breaker, which are what can go wrong.
 *
 * Replies are configured per account, so tests do not affect each other.
 */
public class AccountServiceStub implements AutoCloseable {

    public record Reply(int status, String body, Duration delay) {

        public static Reply activeIn(String currency) {
            return new Reply(200, "{\"status\": \"ACTIVE\", \"currency\": \"" + currency + "\"}",
                    Duration.ZERO);
        }

        public static Reply error(int status) {
            return new Reply(status, "", Duration.ZERO);
        }

        public Reply after(Duration delay) {
            return new Reply(status, body, delay);
        }
    }

    private final HttpServer server;
    private final Map<UUID, Reply> replies = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicInteger> calls = new ConcurrentHashMap<>();

    public AccountServiceStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/accounts/", this::handle);
        server.start();
    }

    public String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** An account without a reply is unknown: 404. */
    public void reply(UUID accountId, Reply reply) {
        replies.put(accountId, reply);
    }

    public int calls(UUID accountId) {
        return calls.getOrDefault(accountId, new AtomicInteger()).get();
    }

    private void handle(HttpExchange exchange) throws IOException {
        UUID accountId = UUID.fromString(exchange.getRequestURI().getPath().split("/")[2]);
        Reply reply = replies.getOrDefault(accountId, Reply.error(404));
        calls.computeIfAbsent(accountId, id -> new AtomicInteger()).incrementAndGet();

        try {
            Thread.sleep(reply.delay());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(reply.status(), body.length == 0 ? -1 : body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
