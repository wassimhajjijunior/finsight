package com.finsight.aiservice.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stands in for the Hugging Face API: no key, no cost, no network.
 * Every text gets the same vector, so a search can only be narrowed by its filter.
 */
public class HuggingFaceStub implements AutoCloseable {

    private static final int DIMENSIONS = 768;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Set<String> failOnce = ConcurrentHashMap.newKeySet();
    private final Map<String, AtomicInteger> outages = new ConcurrentHashMap<>();
    private final Map<String, Duration> delays = new ConcurrentHashMap<>();
    private final HttpServer server;

    public HuggingFaceStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** Answer 503 to the next request that contains this text. */
    public void failOnceFor(String text) {
        failOnce.add(text);
    }

    /** Answer 503 to every request that contains this text. The result counts them. */
    public AtomicInteger failAlwaysFor(String text) {
        return outages.computeIfAbsent(text, key -> new AtomicInteger());
    }

    /** Answer late to every request that contains this text. */
    public void delay(String text, Duration delay) {
        delays.put(text, delay);
    }

    private void handle(HttpExchange exchange) throws IOException {
        JsonNode inputs = objectMapper.readTree(exchange.getRequestBody()).path("inputs");
        boolean fail = failOnce.removeIf(text -> inputs.toString().contains(text));
        for (var outage : outages.entrySet()) {
            if (inputs.toString().contains(outage.getKey())) {
                outage.getValue().incrementAndGet();
                fail = true;
            }
        }
        for (var delay : delays.entrySet()) {
            if (inputs.toString().contains(delay.getKey())) {
                sleep(delay.getValue());
            }
        }

        if (fail) {
            exchange.sendResponseHeaders(503, -1);
        } else {
            float[][] vectors = new float[inputs.size()][DIMENSIONS];
            for (float[] vector : vectors) {
                Arrays.fill(vector, 0.1f);
            }
            byte[] body = objectMapper.writeValueAsBytes(vectors);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
        exchange.close();
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
