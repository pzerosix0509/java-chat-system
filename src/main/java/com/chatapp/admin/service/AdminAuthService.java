package com.chatapp.admin.service;

import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.admin.dto.AdminProfile;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.auth.ChatClientAuthGateway;
import com.chatapp.user.auth.LoginRequest;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/** Owns the admin credential for the lifetime of one signed-in shell. */
public final class AdminAuthService {
    private final ChatClientAuthGateway gateway;
    private String token;
    private HeartbeatTask transport;

    public HeartbeatTask transport() { return transport; }

    public AdminAuthService() {
        this(new ChatClientAuthGateway());
    }

    public AdminAuthService(ChatClientAuthGateway gateway) {
        this.gateway = gateway;
    }

    public CompletableFuture<AdminProfile> authenticate(String identifier, String password) {
        return gateway.login(new LoginRequest(identifier, password), "ADMIN").thenApply(result -> {
            if (!result.isAdmin()) throw new AuthFailure("FORBIDDEN", "Cần tài khoản quản trị.");
            token = result.sessionToken();
            transport = gateway.takeConnection(token);
            String name = result.fullName().isBlank() ? result.username() : result.fullName();
            int letters = Math.min(2, name.codePointCount(0, name.length()));
            String initials = name.substring(0, name.offsetByCodePoints(0, letters)).toUpperCase(Locale.ROOT);
            return new AdminProfile(result.userId(), result.username(), name, result.email(), "Quản trị viên", initials);
        });
    }

    public CompletableFuture<Void> logout() {
        return gateway.logout(token, transport).thenRun(() -> {
            token = null;
            transport.close();
            gateway.close();
        });
    }
}
