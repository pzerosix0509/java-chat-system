package com.chatapp.user.service;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.session.UserSession;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** User-client service for LLM rewrite/suggest actions. */
public final class LlmAssistService {
    public enum Mode { REWRITE, SUGGEST_REPLY }

    private final Supplier<HeartbeatTask> transport;

    public LlmAssistService(UserSession session) {
        this(() -> Objects.requireNonNull(session, "session").transport());
    }

    private LlmAssistService(Supplier<HeartbeatTask> transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public CompletableFuture<String> rewrite(String text) { return run(Mode.REWRITE, text); }
    public CompletableFuture<String> suggestReply(String text) { return run(Mode.SUGGEST_REPLY, text); }

    private CompletableFuture<String> run(Mode mode, String text) {
        String input = text == null ? "" : text.strip();
        if (input.isEmpty()) return CompletableFuture.failedFuture(new AuthFailure("VALIDATION", "Vui lòng nhập nội dung cần hỗ trợ."));
        HeartbeatTask current = transport.get();
        if (current == null) return CompletableFuture.failedFuture(new AuthFailure("INVALID_SESSION", "Phiên đăng nhập không còn hiệu lực."));
        ObjectNode payload = Protocol.object().put("text", input).put("mode", mode.name());
        return current.request(DomainRequest.LLM_REWRITE.name(), payload).handle((response, failure) -> {
            if (failure != null) throw toAuthFailure(failure);
            String out = response.path("result").path("text").asText("").strip();
            if (out.isEmpty()) throw new AuthFailure("MALFORMED", "Phản hồi LLM không hợp lệ.");
            return out;
        });
    }

    private static AuthFailure toAuthFailure(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        if (cause instanceof Protocol.Failure remote) return new AuthFailure(remote.code(), remote.getMessage());
        if (cause instanceof TimeoutException) return new AuthFailure("TIMEOUT", "LLM không phản hồi kịp thời.");
        if (cause instanceof IOException) return new AuthFailure("NETWORK", "Không thể kết nối đến server.");
        if (cause instanceof AuthFailure authFailure) return authFailure;
        return new AuthFailure("NETWORK", "Không thể gọi trợ lý LLM.");
    }
}
