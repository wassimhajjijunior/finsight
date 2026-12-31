package com.finsight.aiservice.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** Stands in for the Groq chat API. It answers "Answer 1", then "Answer 2", and so on. */
public class GroqStub implements AutoCloseable {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<String> prompts = new CopyOnWriteArrayList<>();
    private final HttpServer server;
    private volatile Duration delay;
    private volatile boolean down;

    public GroqStub() throws IOException {
        reset();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    public final void reset() {
        prompts.clear();
        delay = Duration.ZERO;
        down = false;
    }

    public void answerAfter(Duration delay) {
        this.delay = delay;
    }

    public void goDown() {
        down = true;
    }

    /** The user part of every request received. */
    public List<String> prompts() {
        return prompts;
    }

    private void handle(HttpExchange exchange) throws IOException {
        JsonNode request = objectMapper.readTree(exchange.getRequestBody());
        for (JsonNode message : request.path("messages")) {
            if ("user".equals(message.path("role").asText())) {
                prompts.add(message.path("content").asText());
            }
        }

        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        if (down) {
            exchange.sendResponseHeaders(503, -1);
        } else {
            byte[] body = objectMapper.writeValueAsBytes(Map.of(
                    "id", "chatcmpl-1", "object", "chat.completion", "created", 1, "model", "stub",
                    "choices", List.of(Map.of("index", 0, "finish_reason", "stop", "message",
                            Map.of("role", "assistant", "content", "Answer " + prompts.size())))));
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
