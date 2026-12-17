package com.chatapp.server;

import com.chatapp.common.config.AppConfig;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LlmSecurityTest {
    @Test void parserDiagnosticsAndUsageErrorsDoNotExposeProviderSecrets() throws Exception {
        String secret = "PRIVATE_PROMPT_AND_API_KEY_FIXTURE";
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = ("{\"" + secret + "\": invalid}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        server.start();
        try {
            var config = new AppConfig.Llm(true, "test", "http://127.0.0.1:" + server.getAddress().getPort() + "/", "test", secret, 3);
            var failure = assertThrows(IOException.class, () -> new LlmClient(config).complete("REWRITE", "test"));
            assertEquals("LLM provider returned invalid JSON.", failure.getMessage());
            assertNull(failure.getCause());
            assertEquals("IOException", LlmService.safeError(new IOException(secret)));
        } finally { server.stop(0); }
    }
    @Test void disabledAndEmptyRequestsNeverCallProvider() {
        var disabled = new AppConfig.Llm(false, "test", "https://example.test", "test", "", 3);
        assertThrows(IllegalStateException.class, () -> new LlmClient(disabled).complete("REWRITE", "text"));
        var enabled = new AppConfig.Llm(true, "test", "https://example.test", "test", "test", 3);
        assertThrows(IllegalArgumentException.class, () -> new LlmClient(enabled).complete("REWRITE", null));
        assertThrows(IllegalArgumentException.class, () -> new LlmClient(enabled).complete("REWRITE", "  "));
    }

    @Test void providerResponsesAreValidatedAndLongPromptsAreBounded() throws Exception {
        var response = new java.util.concurrent.atomic.AtomicReference<>("{\"choices\":[{\"message\":{\"content\":\" hello \"}}],\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":2}}");
        var status = new java.util.concurrent.atomic.AtomicInteger(200);
        var input = new java.util.concurrent.atomic.AtomicReference<String>();
        var authorization = new java.util.concurrent.atomic.AtomicReference<String>();
        var path = new java.util.concurrent.atomic.AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            path.set(exchange.getRequestURI().getPath());
            input.set(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            byte[] body = response.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        server.start();
        try {
            var client = new LlmClient(config(server, "/v1/", 3));
            assertThrows(IllegalArgumentException.class, () -> client.complete("REWRITE", "x".repeat(4001)));
            assertNull(input.get());
            var result = client.complete("SUGGEST_REPLY", "x".repeat(4000));
            assertEquals("hello", result.text()); assertEquals(3, result.inputTokens()); assertEquals(2, result.outputTokens());
            assertEquals("Bearer fixture", authorization.get());
            assertEquals("/v1/chat/completions", path.get());
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            var request = mapper.readTree(input.get());
            assertEquals("test", request.path("model").textValue());
            assertTrue(request.at("/messages/0/content").asText().contains("gợi ý một câu trả lời"));
            assertEquals("user", request.at("/messages/1/role").textValue());
            assertEquals("x".repeat(4000), request.at("/messages/1/content").textValue());
            response.set("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");
            var fullEndpointClient = new LlmClient(config(server, "/v1/chat/completions", 3));
            result = fullEndpointClient.complete("REWRITE", "test"); assertNull(result.inputTokens()); assertNull(result.outputTokens());
            assertEquals("/v1/chat/completions", path.get());
            assertTrue(mapper.readTree(input.get()).at("/messages/0/content").asText().contains("chỉnh lại câu"));
            for (String invalid : new String[]{"{}", "null", "", "{\"choices\":[{\"message\":{\"content\":123}}]}"}) {
                response.set(invalid);
                assertThrows(IOException.class, () -> fullEndpointClient.complete("REWRITE", "test"));
            }
            var context = mapper.createArrayNode();
            context.addObject().put("text", "Context fixture").put("mine", false).put("senderId", 7);
            var providerReply = mapper.createObjectNode();
            var providerMessage = providerReply.putArray("choices").addObject().putObject("message");
            providerMessage.put("content", "[\"Option A\",\"Option B\",\"Option C\"]");
            response.set(providerReply.toString());
            assertEquals(java.util.List.of("Option A", "Option B", "Option C"),
                    fullEndpointClient.suggest(context, "Draft fixture").options());
            var messages = mapper.readTree(input.get()).path("messages");
            assertEquals("system", messages.get(0).path("role").asText());
            assertFalse(messages.get(0).path("content").asText().contains("Context fixture"));
            assertEquals("user", messages.get(1).path("role").asText());
            var userPayload = mapper.readTree(messages.get(1).path("content").asText());
            assertEquals("Draft fixture", userPayload.path("input").asText());
            assertEquals(context, userPayload.path("context"));
            for (String invalid : new String[]{"[\"A\",\"B\"]", "[\"A\",\"A\",\"C\"]",
                    "[\"A\",\"B\",\"C\",\"D\"]", "[\"A\",\"B\",\"C\"] true"}) {
                providerMessage.put("content", invalid);
                response.set(providerReply.toString());
                var error = assertThrows(LlmClient.ProviderFailure.class,
                        () -> fullEndpointClient.suggest(context, "Draft fixture"));
                assertEquals("LLM_FORMAT", error.code());
            }
            for (var expected : java.util.Map.of(401, "LLM_AUTH", 403, "LLM_AUTH",
                    404, "LLM_ENDPOINT_MODEL", 429, "LLM_RATE_LIMIT").entrySet()) {
                status.set(expected.getKey());
                response.set("PRIVATE_PROVIDER_ERROR");
                var error = assertThrows(LlmClient.ProviderFailure.class, () -> fullEndpointClient.complete("REWRITE", "test"));
                assertEquals(expected.getValue(), LlmService.safeError(error));
                assertFalse(error.getMessage().contains(response.get()));
            }
            status.set(503);
            assertEquals("LLM provider error: HTTP 503", assertThrows(IOException.class, () -> fullEndpointClient.complete("REWRITE", "test")).getMessage());
        } finally { server.stop(0); }
    }

    @Test void timeoutCoversProviderBodyAndNetworkErrorsAreSanitized() throws Exception {
        var release = new CountDownLatch(1);
        var headersSent = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var config = config(server, "/v1", 1);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 10);
                headersSent.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        var client = new LlmClient(config);
        try {
            var failure = assertThrows(LlmClient.ProviderFailure.class, () -> client.complete("REWRITE", "hello"));
            assertEquals(0, headersSent.getCount());
            assertEquals("LLM_TIMEOUT", failure.code());
        } finally {
            release.countDown();
            server.stop(0);
        }
        var failure = assertThrows(LlmClient.ProviderFailure.class, () -> client.complete("REWRITE", "hello"));
        assertEquals("LLM_NETWORK", failure.code());
        assertNull(failure.getCause());
    }

    private static AppConfig.Llm config(HttpServer server, String path, int timeoutSeconds) {
        return new AppConfig.Llm(true, "test", "http://127.0.0.1:" + server.getAddress().getPort() + path,
                "test", "fixture", timeoutSeconds);
    }
}
