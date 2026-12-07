package com.chatapp.user.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;

class AuthValidationTest {
    @Test
    void validatesPasswordChangeWithoutNormalizingPasswords() {
        assertTrue(AuthValidation.validatePasswordChange("", "12345678", "12345678").isPresent());
        assertTrue(AuthValidation.validatePasswordChange("current", "1234567", "1234567").isPresent());
        assertTrue(AuthValidation.validatePasswordChange("current", " 12345678 ", "12345678").isPresent());
        assertTrue(AuthValidation.validatePasswordChange("current", "12345678", null).isPresent());
        assertTrue(AuthValidation.validatePasswordChange("12345678", "12345678", "12345678").isPresent());
        assertTrue(AuthValidation.validatePasswordChange("12345678", "12345678 ", "12345678 ").isEmpty());
        assertTrue(AuthValidation.validatePasswordChange("current", "12345678", "12345678").isEmpty());
        assertTrue(AuthValidation.validatePasswordChange(" current ", " 12345678 ", " 12345678 ").isEmpty());
    }

    @Test
    void loginRejectsBlankIdentifierAndPassword() {
        assertTrue(AuthValidation.validateLogin("  ", "secret12").isPresent());
        assertTrue(AuthValidation.validateLogin(null, "secret12").isPresent());
        assertTrue(AuthValidation.validateLogin("hieu", "").isPresent());
        assertTrue(AuthValidation.validateLogin("hieu", null).isPresent());
    }

    @Test
    void loginAcceptsIdentifierAndPassword() {
        assertEquals(Optional.empty(), AuthValidation.validateLogin("hieu", "secret12"));
    }

    @Test
    void registerChecksNameUsernameAndEmailBoundaries() {
        assertTrue(invalid("A", "hieu_1", "hieu@example.com").isPresent());
        assertTrue(invalid("Hieu", "ab", "hieu@example.com").isPresent());
        assertTrue(invalid("Hieu", "bad-name", "hieu@example.com").isPresent());
        assertTrue(invalid("Hieu", "hieu_1", "not-an-email").isPresent());
        assertEquals(
            Optional.empty(),
            AuthValidation.validateRegister("Hieu", "hieu_1", "hieu@example.com", "secret12", "secret12")
        );
    }

    @Test
    void registerChecksPasswordAndConfirmation() {
        assertTrue(AuthValidation.validateRegister(
            "Hieu", "hieu_1", "hieu@example.com", "short", "short"
        ).isPresent());
        assertTrue(AuthValidation.validateRegister(
            "Hieu", "hieu_1", "hieu@example.com", null, null
        ).isPresent());
        assertTrue(AuthValidation.validateRegister(
            "Hieu", "hieu_1", "hieu@example.com", "secret12", "secret2"
        ).isPresent());
    }

    private static Optional<String> invalid(String name, String username, String email) {
        return AuthValidation.validateRegister(name, username, email, "secret12", "secret12");
    }
}
