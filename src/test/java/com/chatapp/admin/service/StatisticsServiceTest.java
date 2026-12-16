package com.chatapp.admin.service;

import com.chatapp.common.network.Protocol;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StatisticsServiceTest {
    @Test void retainsAllTwelveMonthsIncludingZero() {
        var result = Protocol.object().put("year", 2026);
        var months = result.putArray("items");
        for (int month = 1; month <= 12; month++) {
            months.addObject().put("month", month).put("count", 0);
        }
        assertEquals(Collections.nCopies(12, 0L), StatisticsService.monthlyValues(result, 2026));

        ((ObjectNode) months.get(0)).put("count", 3);
        ((ObjectNode) months.get(11)).put("count", Long.MAX_VALUE);
        var values = StatisticsService.monthlyValues(result, 2026);
        assertEquals(3L, values.getFirst());
        assertEquals(0L, values.get(1));
        assertEquals(Long.MAX_VALUE, values.getLast());
        assertThrows(IllegalArgumentException.class, () -> StatisticsService.monthlyValues(result, 2025));
        months.remove(5);
        assertThrows(IllegalArgumentException.class, () -> StatisticsService.monthlyValues(result, 2026));
    }
}
