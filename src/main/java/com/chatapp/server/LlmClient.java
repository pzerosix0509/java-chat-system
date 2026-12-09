package com.chatapp.server;

import com.chatapp.common.config.AppConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Minimal OpenAI-compatible chat-completions client. API key comes from config/env. */
public final class LlmClient {
    public record Result(String text, Integer inputTokens, Integer outputTokens) {}

    private final AppConfig.Llm config;
    private final HttpClient http;
    private final ObjectMapper mapper;

    public LlmClient(AppConfig.Llm config) {
        this(config, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(Math.max(5, config.timeoutSeconds()))).build(), new ObjectMapper());
    }

    LlmClient(AppConfig.Llm config, HttpClient http, ObjectMapper mapper) {
        this.config = Objects.requireNonNull(config, "config");
        this.http = Objects.requireNonNull(http, "http");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    public Result complete(String mode, String input) throws IOException, InterruptedException {
        if (!config.enabled()) throw new IllegalStateException("Tính năng LLM chưa được cấu hình.");
        String prompt = input == null ? "" : input.strip();
        if (prompt.isEmpty()) throw new IllegalArgumentException("Vui lòng nhập nội dung cần hỗ trợ.");
        if (prompt.length() > 4000) prompt = prompt.substring(0, 4000);

        String system = "SUGGEST_REPLY".equalsIgnoreCase(mode)
                ? "Bạn là trợ lý chat. Hãy gợi ý một câu trả lời ngắn gọn, tự nhiên, lịch sự bằng cùng ngôn ngữ với tin nhắn. Chỉ trả về nội dung gợi ý."
                : "Bạn là trợ lý chat. Hãy chỉnh lại câu cho rõ ràng, lịch sự, tự nhiên, giữ nguyên ý và ngôn ngữ. Chỉ trả về câu đã chỉnh.";

        Map<String, Object> body = Map.of(
                "model", config.model(),
                "temperature", 0.4,
                "messages", List.of(
                        Map.of("role", "system", "content", system),
                        Map.of("role", "user", "content", prompt)
                )
        );

        HttpRequest request = HttpRequest.newBuilder(URI.create(config.endpoint()))
                .timeout(Duration.ofSeconds(config.timeoutSeconds()))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + config.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) {
            throw new IOException("LLM provider error: HTTP " + response.statusCode());
        }
        JsonNode root;
        try {
            root = mapper.readTree(response.body());
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            // Do not propagate parser excerpts from an untrusted provider response.
            throw new IOException("LLM provider returned invalid JSON.");
        }
        String text = root.path("choices").path(0).path("message").path("content").asText("").strip();
        if (text.isEmpty()) throw new IOException("LLM provider returned empty content.");
        JsonNode usage = root.path("usage");
        Integer in = usage.hasNonNull("prompt_tokens") ? usage.get("prompt_tokens").asInt() : null;
        Integer out = usage.hasNonNull("completion_tokens") ? usage.get("completion_tokens").asInt() : null;
        return new Result(text, in, out);
    }
}
