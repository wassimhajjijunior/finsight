package com.finsight.budgetservice.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/**
 * Stands in for transaction-service over real HTTP. A mocked Feign client would skip
 * the date format, the timeouts and the circuit breaker, which are what can go wrong.
 *
 * Replies are configured per account, so tests do not affect each other.
 */
public class TransactionServiceStub implements AutoCloseable {

    public record Reply(int status, String body, Duration delay) {

        public static Reply spent(String amount) {
            return new Reply(200, amount, Duration.ZERO);
        }

        public static Reply unavailable() {
            return new Reply(503, "", Duration.ZERO);
        }

        public Reply after(Duration delay) {
            return new Reply(status, body, delay);
        }
    }

    private final HttpServer server;
    private final Map<UUID, Deque<Reply>> replies = new ConcurrentHashMap<>();
    private final Map<UUID, List<String>> queries = new ConcurrentHashMap<>();

    public TransactionServiceStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/transactions/spending-summary", this::handle);
        server.start();
    }

    public String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** Give these replies in order. The last one repeats. */
    public void reply(UUID accountId, Reply... next) {
        replies.put(accountId, new ArrayDeque<>(List.of(next)));
    }

    /** The decoded query string of every request received for this account. */
    public List<String> requests(UUID accountId) {
        return queries.getOrDefault(accountId, List.of());
    }

    private void handle(HttpExchange exchange) throws IOException {
        MultiValueMap<String, String> params =
                UriComponentsBuilder.fromUri(exchange.getRequestURI()).build().getQueryParams();
        UUID accountId = UUID.fromString(params.getFirst("accountId"));

        Reply reply = nextReply(accountId);
        queries.computeIfAbsent(accountId, id -> new CopyOnWriteArrayList<>())
                .add(URLDecoder.decode(exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8));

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

    private Reply nextReply(UUID accountId) {
        Deque<Reply> queue = replies.get(accountId);
        synchronized (queue) {
            return queue.size() > 1 ? queue.poll() : queue.peek();
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
