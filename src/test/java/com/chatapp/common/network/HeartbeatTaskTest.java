package com.chatapp.common.network;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HeartbeatTaskTest {
    @Test void reconnectDelaysDoubleToSixteenSeconds() {
        assertArrayEquals(new long[]{1, 2, 4, 8, 16, 16},
            java.util.stream.IntStream.rangeClosed(1, 6).mapToLong(HeartbeatTask::backoff).toArray());
    }
}
