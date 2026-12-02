package com.chatapp.user.auth;

/**
 * Identity returned by the server. The session token is issued server-side;
 * the client never supplies a userId when authenticating.
 */
public record AuthResult(
    String sessionToken,
    long userId,
    String username,
    String fullName,
    String role,
    String email
) {
    public AuthResult(String token, long userId, String username, String fullName, String role) {
        this(token, userId, username, fullName, role, "");
    }
    public boolean isAdmin() {
        return "ADMIN".equalsIgnoreCase(role == null ? "" : role);
    }
}
