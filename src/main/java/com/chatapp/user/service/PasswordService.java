package com.chatapp.user.service;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;

public final class PasswordService {
    private final HeartbeatTask transport;

    public PasswordService(HeartbeatTask transport) {
        this.transport = transport;
    }

    public CompletableFuture<Void> changePassword(String currentPassword, String newPassword) {
        var payload = Protocol.object()
                .put("currentPassword", currentPassword)
                .put("newPassword", newPassword);
        return transport.request(DomainRequest.AUTH_PASSWORD_CHANGE.name(), payload).handle((response, error) -> {
            if (error == null) return null;
            while (error instanceof CompletionException wrapper && wrapper.getCause() != null) {
                error = wrapper.getCause();
            }
            if (error instanceof Protocol.Failure remote) {
                throw new AuthFailure(remote.code(), remote.getMessage());
            }
            if (error instanceof TimeoutException) {
                throw new AuthFailure("TIMEOUT", "Chưa xác nhận được kết quả. Hãy kiểm tra lại trạng thái đăng nhập.");
            }
            throw new AuthFailure("NETWORK", "Mất kết nối khi đổi mật khẩu.");
        });
    }
}
