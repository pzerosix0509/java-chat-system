package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdminSpamReportsTest {
    @Test void validatesReviewInputsAndPreventsIdentityOverrides() throws Exception {
        var lock = Protocol.object().put("reportId", 1).put("decision", "LOCK")
            .put("duration", "7_DAYS").put("reason", " report violation ");
        var decision = AdminSpamReports.decision(lock);
        assertTrue(decision.locksAccount());
        assertEquals(168, decision.lockHours());
        assertEquals("report violation", decision.reason());
        assertEquals(0, AdminSpamReports.decision(lock.deepCopy().put("duration", "PERMANENT")).lockHours());
        assertEquals("DISMISSED", AdminSpamReports.decision(Protocol.object().put("decision", "DISMISS")).status());
        for (var invalid : java.util.List.of(lock.deepCopy().put("reviewedBy", 2), lock.deepCopy().put("userId", 2),
            lock.deepCopy().put("duration", "UNKNOWN"), lock.deepCopy().put("reason", " "),
            lock.deepCopy().put("reason", "a".repeat(501)))) {
            assertEquals("VALIDATION", assertThrows(Protocol.Failure.class, () -> AdminSpamReports.decision(invalid)).code());
        }
    }

    @Test void acceptsOnlyTheDeclaredSortOrders() throws Exception {
        assertEquals("r.created_at DESC, r.report_id DESC", AdminSpamReports.orderBy("NEWEST"));
        assertEquals("r.created_at ASC, r.report_id ASC", AdminSpamReports.orderBy("OLDEST"));
        assertEquals("lower(accused.username) ASC, r.report_id ASC", AdminSpamReports.orderBy("USERNAME"));
        assertEquals("VALIDATION", assertThrows(Protocol.Failure.class, () -> AdminSpamReports.orderBy("status")).code());
    }
}
