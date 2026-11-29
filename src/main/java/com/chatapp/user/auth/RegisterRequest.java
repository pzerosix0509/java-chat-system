package com.chatapp.user.auth;

/** Plain request DTO; confirmPassword is checked locally before sending. */
public record RegisterRequest(
    String fullName,
    String username,
    String email,
    String password,
    String confirmPassword
) {
}
