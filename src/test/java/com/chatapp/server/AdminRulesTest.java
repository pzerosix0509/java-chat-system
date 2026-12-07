package com.chatapp.server;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdminRulesTest {
    @Test void statusTransitionsProtectDeletedAccounts() {
        assertTrue(AdminRules.permitsAction("ACTIVE", "LOCK_USER"));
        assertFalse(AdminRules.permitsAction("LOCKED", "LOCK_USER"));
        assertTrue(AdminRules.permitsAction("LOCKED", "UNLOCK_USER"));
        assertFalse(AdminRules.permitsAction("ACTIVE", "UNLOCK_USER"));
        for (String action : new String[]{"DELETE_USER", "UPDATE_USER", "RESET_PASSWORD"}) {
            assertTrue(AdminRules.permitsAction("ACTIVE", action));
            assertTrue(AdminRules.permitsAction("LOCKED", action));
            assertFalse(AdminRules.permitsAction("DELETED", action));
        }
        assertFalse(AdminRules.permitsAction("DELETED", "UNLOCK_USER"));
    }

    @Test void sortingUsesOnlyKnownColumnsAndDirections() {
        assertEquals("user_id", AdminRules.userOrder("NAME", ""));
        assertEquals("lower(full_name) ASC,user_id", AdminRules.userOrder("NAME", "ASC"));
        assertEquals("u.created_at DESC,user_id", AdminRules.userOrder("CREATED", "DESC"));
        assertThrows(IllegalArgumentException.class, () -> AdminRules.userOrder("unknown", "ASC"));
        assertThrows(IllegalArgumentException.class, () -> AdminRules.userOrder("NAME", "unknown"));
    }
}
