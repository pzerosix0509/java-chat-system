package com.chatapp.user.service;

import com.chatapp.common.llm.LlmLimits;
import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.chat.ChatGateway;
import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.session.UserSession;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** User-client service for LLM rewrite/suggest actions. */
public final class LlmAssistService {
    public enum Mode { REWRITE, SUGGEST_REPLY }

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(LlmLimits.MAX_TIMEOUT_SECONDS + 10);
    private final Supplier<HeartbeatTask> transport;

    public LlmAssistService(UserSession session) {
        this(() -> Objects.requireNonNull(session, "session").transport());
    }

    private LlmAssistService(Supplier<HeartbeatTask> transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public CompletableFuture<String> rewrite(String text) { return assist(Mode.REWRITE, text, false, false); }
    public CompletableFuture<String> suggestReply(String text) { return assist(Mode.SUGGEST_REPLY, text, false, false); }

    public CompletableFuture<List<ChatMessageView>> recentContext(ChatGateway history, long conversationId) {
        return recentContext(history, conversationId, null, List.of());
    }

    private CompletableFuture<List<ChatMessageView>> recentContext(ChatGateway history, long conversationId,
                                                                  Long before, List<ChatMessageView> recent) {
        return history.history(conversationId, before, LlmLimits.RECENT_MESSAGES - recent.size()).thenCompose(rows -> {
            if (rows.isEmpty()) return CompletableFuture.completedFuture(recent);
            var combined = new ArrayList<>(rows);
            combined.addAll(recent);
            if (combined.size() >= LlmLimits.RECENT_MESSAGES) {
                return CompletableFuture.completedFuture(List.copyOf(combined.subList(
                        combined.size() - LlmLimits.RECENT_MESSAGES, combined.size())));
            }
            Long cursor = rows.getFirst().messageId();
            if (cursor == null || cursor.equals(before)) {
                return CompletableFuture.failedFuture(new AuthFailure("MALFORMED", "Không thể tải ngữ cảnh hội thoại."));
            }
            // The server may return a short page to stay within the wire frame limit.
            return recentContext(history, conversationId, cursor, combined);
        });
    }

    public CompletableFuture<List<String>> suggestComposer(String draft, List<ChatMessageView> recent, long userId,
                                                            boolean encryptedGroup, boolean confirmed) {
        String input = draft.strip();
        if (input.length() > LlmLimits.INPUT_LENGTH || input.indexOf(0) >= 0) {
            return CompletableFuture.failedFuture(new AuthFailure("VALIDATION", "Nội dung AI tối đa 4000 ký tự."));
        }
        if (encryptedGroup && !confirmed) {
            return CompletableFuture.failedFuture(new AuthFailure("CONSENT", "Hãy xác nhận chia sẻ nội dung đã giải mã."));
        }
        HeartbeatTask current = transport.get();
        if (current == null) {
            return CompletableFuture.failedFuture(new AuthFailure("INVALID_SESSION", "Phiên đăng nhập không còn hiệu lực."));
        }
        ObjectNode payload = Protocol.object().put("input", input);
        var context = payload.putArray("context");
        recent.stream().filter(row -> row.readable() && row.state() == ChatMessageView.DeliveryState.SENT
                        && row.senderId() > 0 && !row.text().isBlank())
                .forEach(row -> context.addObject().put("mine", row.senderId() == userId)
                        .put("senderId", row.senderId()).put("text", row.text()));
        if (input.isEmpty() && context.isEmpty()) {
            return CompletableFuture.failedFuture(new AuthFailure("VALIDATION", "Nhập bản nháp hoặc yêu cầu cho AI."));
        }
        if (payload.toString().getBytes(StandardCharsets.UTF_8).length > Protocol.MAX_FRAME_BYTES - 2048) {
            // Leave room for the request envelope and keep every message represented.
            context.forEach(row -> {
                String text = row.path("text").textValue();
                if (text.length() > 600) {
                    int end = Character.isHighSurrogate(text.charAt(598)) ? 598 : 599;
                    ((ObjectNode) row).put("text", text.substring(0, end) + "…");
                }
            });
        }
        return current.request(DomainRequest.LLM_SUGGEST.name(), payload, REQUEST_TIMEOUT).handle((response, failure) -> {
            if (failure != null) throw toAuthFailure(failure);
            try {
                return LlmLimits.readSuggestions(response.path("result").path("options"));
            } catch (IllegalArgumentException malformed) {
                throw new AuthFailure("MALFORMED", "LLM cần trả về đúng 3 gợi ý khác nhau. Vui lòng thử lại.");
            }
        });
    }

    public static String selectedContext(long conversationId, List<ChatMessageView> selection) {
        if (selection.isEmpty()) {
            throw new AuthFailure("VALIDATION", "Hãy chọn tin nhắn trong cửa sổ chat trước khi mở Trợ lý AI.");
        }
        if (selection.size() > LlmLimits.SELECTED_MESSAGES) {
            throw new AuthFailure("VALIDATION", "Hãy chọn tối đa " + LlmLimits.SELECTED_MESSAGES + " tin nhắn.");
        }
        if (selection.stream().anyMatch(row -> row.conversationId() != conversationId
                || row.state() != ChatMessageView.DeliveryState.SENT || !row.readable() || row.text().isBlank())) {
            throw new AuthFailure("VALIDATION", "Chỉ dùng được tin nhắn đã gửi và đọc được trong hội thoại này.");
        }
        return String.join("\n", selection.stream().map(ChatMessageView::text).toList());
    }

    public CompletableFuture<String> assist(Mode mode, String text, boolean encryptedGroup, boolean confirmed) {
        String input = text == null ? "" : text.strip();
        if (input.isEmpty() || input.indexOf(0) >= 0) {
            return CompletableFuture.failedFuture(new AuthFailure("VALIDATION", "Vui lòng nhập nội dung cần hỗ trợ hợp lệ."));
        }
        if (input.length() > LlmLimits.INPUT_LENGTH) {
            return CompletableFuture.failedFuture(new AuthFailure("VALIDATION",
                    "Nội dung vượt quá " + LlmLimits.INPUT_LENGTH + " ký tự. Hãy rút gọn trước khi gửi."));
        }
        if (encryptedGroup && !confirmed) {
            return CompletableFuture.failedFuture(new AuthFailure("CONSENT", "Hãy xác nhận chia sẻ nội dung đã giải mã."));
        }
        HeartbeatTask current = transport.get();
        if (current == null) return CompletableFuture.failedFuture(new AuthFailure("INVALID_SESSION", "Phiên đăng nhập không còn hiệu lực."));
        ObjectNode payload = Protocol.object().put("text", input).put("mode", mode.name());
        return current.request(DomainRequest.LLM_REWRITE.name(), payload, REQUEST_TIMEOUT).handle((response, failure) -> {
            if (failure != null) throw toAuthFailure(failure);
            var content = response.path("result").path("text");
            String out = content.isTextual() ? content.textValue().strip() : "";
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
