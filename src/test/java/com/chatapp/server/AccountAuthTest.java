package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import com.chatapp.common.security.PasswordHasher;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AccountAuthTest {
    @Test void onlyActiveAccountsWithVerifiedPasswordAndAssignedRoleSucceed() {
        assertEquals("SUCCESS", status("ACTIVE", true, true));
        assertEquals("FAILED", status("ACTIVE", false, true));
        assertEquals("FAILED", status("ACTIVE", true, false));
        assertEquals("LOCKED", status("LOCKED", true, true));
        assertEquals("FAILED", status("DELETED", true, true));
    }

    private String status(String status, boolean role, boolean verified) {
        var account = new AccountRepository.Account(1, "test", "Test", "t@example.test", "", status, role);
        return AccountAuthService.loginStatus(account, verified);
    }

    @Test void verifiesStoredHashesAfterPolicyChanges() {
        var argon = new PasswordHasher("argon2id");
        var bcrypt = new PasswordHasher("bcrypt");
        String password = "a strong test password";
        String first = argon.hash(password);
        String second = bcrypt.hash(password);
        assertNotEquals(first, argon.hash(password));
        assertTrue(bcrypt.verify(password, first));
        assertFalse(bcrypt.verify("wrong", first));
        assertTrue(argon.verify(password, second));
        assertFalse(argon.verify("wrong", second));
        assertFalse(argon.verify(password, password));
        assertThrows(IllegalArgumentException.class, () -> new PasswordHasher("unknown"));

        String boundary = "é".repeat(36);
        assertTrue(bcrypt.supports(boundary));
        assertFalse(bcrypt.supports(boundary + "x"));
        assertTrue(argon.supports(boundary + "x"));
        assertThrows(IllegalArgumentException.class, () -> bcrypt.hash(boundary + "x"));
        assertFalse(argon.verify(boundary + "x", bcrypt.hash(boundary)));
    }

    @Test void dbSessionIdCannotBeUsedAsBearerCredential() throws Exception {
        String token = SessionCredential.issue();
        var key = SessionCredential.key(token);
        assertNotEquals(key, SessionCredential.key(SessionCredential.issue()));
        assertEquals(key, SessionCredential.key(token));
        assertThrows(Protocol.Failure.class, () -> SessionCredential.key(key.toString()));
        assertThrows(Protocol.Failure.class, () -> SessionCredential.key(null));
    }
}
