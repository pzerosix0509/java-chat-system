package com.chatapp.user.auth;

import java.util.concurrent.CompletableFuture;

/**
 * Boundary between the User UI and AUTH-01 on the server.
 * Implementations must never block the JavaFX Application Thread and must
 * never embed demo credentials.
 */
public interface AuthGateway extends AutoCloseable {

    CompletableFuture<AuthResult> login(LoginRequest request);

    CompletableFuture<AuthResult> register(RegisterRequest request);

    CompletableFuture<Void> logout(String sessionToken);

    /** Release listeners/sockets owned by this gateway. */
    @Override default void close() {
    }
}
