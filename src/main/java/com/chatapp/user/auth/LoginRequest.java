package com.chatapp.user.auth;

/** Plain request DTO; no JavaFX dependency. */
public record LoginRequest(String identifier, String password) {
}
