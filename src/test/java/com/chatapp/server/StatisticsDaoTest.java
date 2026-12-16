package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import com.chatapp.admin.dto.FriendStatRow;
import com.chatapp.admin.dto.UserRow;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StatisticsDaoTest {
    @Test void convertsInclusiveVietnamDatesToHalfOpenUtcRange() throws Exception {
        var from = LocalDate.of(2026, 12, 8);
        var to = from.plusDays(1);
        var range = StatisticsDao.dateRange(from, to);
        assertEquals(Instant.parse("2026-12-07T17:00:00Z"), range.start().toInstant());
        assertEquals(Instant.parse("2026-12-09T17:00:00Z"), range.endExclusive().toInstant());
        assertNull(StatisticsDao.dateRange(null, to).start());
        assertNull(StatisticsDao.dateRange(from, null).endExclusive());
        assertEquals(86_400, StatisticsDao.dateRange(from, from).endExclusive().toEpochSecond()
            - range.start().toEpochSecond());
        assertThrows(Protocol.Failure.class, () -> StatisticsDao.dateRange(to, from));
    }

    @Test void convertsVietnamYearBoundariesAndRejectsUnsupportedYears() throws Exception {
        var year = StatisticsDao.yearRange(2026);
        assertEquals(Instant.parse("2025-12-31T17:00:00Z"), year.start().toInstant());
        assertEquals(Instant.parse("2026-12-31T17:00:00Z"), year.endExclusive().toInstant());
        assertThrows(Protocol.Failure.class, () -> StatisticsDao.yearRange(0));
        assertThrows(Protocol.Failure.class, () -> StatisticsDao.yearRange(10_000));
    }

    @Test void validatesZeroAndOnlyRecognizedSortAndComparison() throws Exception {
        assertEquals(0L, StatisticsDao.nonnegative(Protocol.object().put("count", 0), "count"));
        assertEquals(Long.MAX_VALUE, StatisticsDao.nonnegative(Protocol.object().put("count", Long.MAX_VALUE), "count"));
        assertNull(StatisticsDao.nonnegative(Protocol.object(), "count"));
        for (var payload : java.util.List.of(Protocol.object().put("count", -1),
                Protocol.object().put("count", 1.5), Protocol.object().put("count", "1"))) {
            assertThrows(Protocol.Failure.class, () -> StatisticsDao.nonnegative(payload, "count"));
        }
        assertEquals("=", StatisticsDao.operator("EQ"));
        assertEquals("<", StatisticsDao.operator("LT"));
        assertEquals(">", StatisticsDao.operator("GT"));
        assertThrows(Protocol.Failure.class, () -> StatisticsDao.operator("GTE"));
        assertEquals("lower(u.full_name) DESC, u.user_id ASC", StatisticsDao.orderBy("NAME", "DESC", true));
        assertThrows(Protocol.Failure.class, () -> StatisticsDao.orderBy("DIRECT", "ASC", false));
        assertThrows(Protocol.Failure.class, () -> StatisticsDao.orderBy("NAME", "BAD", true));
    }

    @Test void checksConsistencyOfCountsReturnedByDatabase() {
        var user = new UserRow(1,"alice","Alice",null,null,null,"alice@example.test",null,UserRow.Status.ACTIVE);
        assertEquals(0, new FriendStatRow(user, 0, 0, 0).totalConnections());
        assertEquals(3, new FriendStatRow(user, 2, 1, 3).totalConnections());
        assertThrows(IllegalArgumentException.class, () -> new FriendStatRow(user, 2, 1, 4));
    }
}
