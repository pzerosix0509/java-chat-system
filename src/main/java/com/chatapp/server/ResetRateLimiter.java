package com.chatapp.server;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class ResetRateLimiter {
    private static final int WINDOW_SECONDS = 900;
    private final Map<String, Deque<Instant>> emailSends = new HashMap<>();
    private final Map<String, Deque<Instant>> ipRequests = new HashMap<>();
    private final Map<String, Deque<Instant>> emailFailures = new HashMap<>();
    private final Map<UUID, Deque<Instant>> codeFailures = new HashMap<>();
    private Instant nextCleanup = Instant.MIN;

    synchronized boolean reserveSend(String email, String ip, Instant now) {
        cleanup(now);
        var requests = entries(ipRequests, ip, now);
        if (requests.size() >= 20) return false;
        requests.addLast(now);
        var sends = entries(emailSends, email, now);
        if (sends.size() >= 3 || (!sends.isEmpty() && sends.getLast().plusSeconds(60).isAfter(now))) return false;
        sends.addLast(now);
        return true;
    }

    synchronized boolean canGuess(String email, UUID id, Instant now) {
        cleanup(now);
        return count(emailFailures, email, now) < 10 && count(codeFailures, id, now) < 5;
    }

    synchronized boolean failedGuess(String email, UUID id, Instant now) {
        entries(emailFailures, email, now).addLast(now);
        var failures = entries(codeFailures, id, now);
        failures.addLast(now);
        return failures.size() >= 5;
    }

    private void cleanup(Instant now) {
        if (now.isBefore(nextCleanup)) return;
        for (var map : java.util.List.of(emailSends, ipRequests, emailFailures, codeFailures)) {
            map.values().removeIf(times -> {
                prune(times, now);
                return times.isEmpty();
            });
        }
        nextCleanup = now.plusSeconds(60);
    }

    private static <K> Deque<Instant> entries(Map<K, Deque<Instant>> map, K key, Instant now) {
        var times = map.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        prune(times, now);
        return times;
    }

    private static <K> int count(Map<K, Deque<Instant>> map, K key, Instant now) {
        var times = map.get(key);
        if (times == null) return 0;
        prune(times, now);
        return times.size();
    }

    private static void prune(Deque<Instant> times, Instant now) {
        while (!times.isEmpty() && !times.getFirst().plusSeconds(WINDOW_SECONDS).isAfter(now)) times.removeFirst();
    }
}
