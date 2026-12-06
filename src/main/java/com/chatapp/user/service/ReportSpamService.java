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

/** User-client service for submitting spam reports. */
public final class ReportSpamService {
    private final Supplier<HeartbeatTask> transport;

    public ReportSpamService(UserSession session) {
        this(() -> Objects.requireNonNull(session, "session").transport());
    }

    private ReportSpamService(Supplier<HeartbeatTask> transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    public CompletableFuture<Long> reportUser(String reportedUsername, String reason, String details) {
        String username = reportedUsername == null ? "" : reportedUsername.strip();
        if (username.isEmpty()) {
            return CompletableFuture.failedFuture(new AuthFailure("VALIDATION", "Vui lòng nhập người dùng cần báo cáo."));
        }
        HeartbeatTask current = transport.get();
        if (current == null) {
            return CompletableFuture.failedFuture(new AuthFailure("INVALID_SESSION", "Phiên đăng nhập không còn hiệu lực."));
        }
        ObjectNode payload = Protocol.object()
                .put("reportedUsername", username)
                .put("reason", reason == null ? "SPAM" : reason.strip())
                .put("details", details == null ? "" : details.strip());
        return current.request(DomainRequest.REPORT_CREATE.name(), payload).handle((response, failure) -> {
            if (failure != null) throw toAuthFailure(failure);
            long id = response.path("result").path("reportId").asLong(0);
            if (id <= 0) throw new AuthFailure("MALFORMED", "Phản hồi báo cáo không hợp lệ.");
            return id;
        });
    }

    private static AuthFailure toAuthFailure(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        if (cause instanceof Protocol.Failure remote) return new AuthFailure(remote.code(), remote.getMessage());
        if (cause instanceof TimeoutException) return new AuthFailure("TIMEOUT", "Server không phản hồi kịp thời.");
        if (cause instanceof IOException) return new AuthFailure("NETWORK", "Không thể kết nối đến server.");
        if (cause instanceof AuthFailure authFailure) return authFailure;
        return new AuthFailure("NETWORK", "Không thể gửi báo cáo.");
    }
}
