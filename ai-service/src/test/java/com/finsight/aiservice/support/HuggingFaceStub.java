package com.finsight.aiservice.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * Stands in for the Hugging Face API: no key, no cost, no network.
 * Every text gets the same vector, so a search can only be narrowed by its filter.
 */
public class HuggingFaceStub implements AutoCloseable {

    private static final int DIMENSIONS = 768;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Set<String> failOnce = ConcurrentHashMap.newKeySet();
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

    private void handle(HttpExchange exchange) throws IOException {
        JsonNode inputs = objectMapper.readTree(exchange.getRequestBody()).path("inputs");
        boolean fail = failOnce.removeIf(text -> inputs.toString().contains(text));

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

    @Override
    public void close() {
        server.stop(0);
    }
}
