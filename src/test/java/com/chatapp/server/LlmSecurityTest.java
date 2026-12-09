package com.chatapp.server;

import com.chatapp.common.config.AppConfig;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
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
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            input.set(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            byte[] body = response.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        server.start();
        try {
            var client = new LlmClient(new AppConfig.Llm(true, "test", "http://127.0.0.1:" + server.getAddress().getPort(), "test", "fixture", 3));
            var result = client.complete("SUGGEST_REPLY", "x".repeat(4100));
            assertEquals("hello", result.text()); assertEquals(3, result.inputTokens()); assertEquals(2, result.outputTokens());
            assertEquals(4000, new com.fasterxml.jackson.databind.ObjectMapper().readTree(input.get()).path("messages").path(1).path("content").asText().length());
            response.set("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");
            result = client.complete("REWRITE", "test"); assertNull(result.inputTokens()); assertNull(result.outputTokens());
            response.set("{}"); assertThrows(IOException.class, () -> client.complete("REWRITE", "test"));
            status.set(503); assertEquals("LLM provider error: HTTP 503", assertThrows(IOException.class, () -> client.complete("REWRITE", "test")).getMessage());
        } finally { server.stop(0); }
    }

}
