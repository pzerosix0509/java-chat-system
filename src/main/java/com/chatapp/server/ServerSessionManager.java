package com.chatapp.server;

import com.chatapp.common.util.DbUtil;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import com.chatapp.common.network.Protocol;
import com.chatapp.server.MessageRouter.Events;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;

/** One live socket per user. All registry transitions compare the actual binding. */
final class ServerSessionManager implements AutoCloseable {
    private final AccountAuthService auth;
    private final PresenceService presence;
    private final Clock clock;
    private final AccountStatusListener accountChanges;
    private final Duration timeout;
    private final Map<Long, Binding> users = new HashMap<>();
    private final Map<Events, Binding> sockets = new HashMap<>();
    private final Set<Events> retiring = new HashSet<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());
    private final ExecutorService notifications = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());

    private static final class Binding {
        final long user;
        final String token;
        final Events peer;
        Instant seen;

        Binding(long user, String token, Events peer, Instant now) {
            this.user = user;
            this.token = token;
            this.peer = peer;
            this.seen = now;
        }
    }

    ServerSessionManager(AccountAuthService auth, DbUtil database, Clock clock, Duration timeout) {
        this.auth = auth;
        this.presence = new PresenceService(database);
        this.clock = clock;
        this.timeout = timeout;
        accountChanges = new AccountStatusListener(database, this::accountChanged);
        timer.scheduleWithFixedDelay(this::expire, 1, 1, TimeUnit.SECONDS);
    }

    synchronized void accountChanged(long user) {
        var binding = users.get(user);
        if (binding == null) return;
        try {
            auth.requireUserId(binding.token);
        } catch (Protocol.Failure failure) {
            if ("INVALID_SESSION".equals(failure.code())) {
                disconnected(binding.peer);
                retire(binding.peer, "SESSION_REVOKED");
            }
        }
    }

    synchronized long bind(Events peer, String token) throws Protocol.Failure {
        if (timer.isShutdown()) throw new Protocol.Failure("CLOSED", "Server đang dừng.");
        if (retiring.contains(peer)) throw SessionCredential.invalid();
        long user = auth.requireUserId(token);
        var previous = sockets.get(peer);
        if (previous != null && previous.user != user) disconnected(peer);
        var binding = new Binding(user, token, peer, clock.instant());
        var old = users.put(user, binding);
        sockets.put(peer, binding);
        if (old == null) changed(user, true);
        else if (old.peer != peer) {
            sockets.remove(old.peer);
            retire(old.peer, "SESSION_REPLACED");
        }
        return user;
    }

    long authorize(Events peer, boolean admin) throws Protocol.Failure {
        Binding bound;
        synchronized (this) {
            bound = sockets.get(peer);
            if (bound == null) throw SessionCredential.invalid();
            if (expired(bound.seen, clock.instant(), timeout)) {
                disconnected(peer);
                peer.disconnect();
                throw new Protocol.Failure("DISCONNECTED", "Kết nối đã hết thời gian chờ.");
            }
        }
        try {
            auth.requireUserId(bound.token);
            if (admin) auth.requireAdmin(bound.user, bound.token);
        } catch (Protocol.Failure failure) {
            synchronized (this) {
                if (sockets.get(peer) == bound && "INVALID_SESSION".equals(failure.code())) {
                    disconnected(peer);
                    retire(peer, "SESSION_REVOKED");
                }
            }
            throw failure;
        }
        synchronized (this) {
            if (sockets.get(peer) != bound) throw SessionCredential.invalid();
            bound.seen = clock.instant();
            return bound.user;
        }
    }

    synchronized void loggedOut(long id, String token, Events requester) {
        var binding = users.get(id);
        if (binding != null && binding.token.equals(token)) {
            disconnected(binding.peer);
            if (binding.peer != requester) retire(binding.peer, "SESSION_REVOKED");
        }
    }

    synchronized UUID boundSessionKey(long userId, Events peer) throws Protocol.Failure {
        var binding = sockets.get(peer);
        if (binding == null || binding.user != userId) throw SessionCredential.invalid();
        return SessionCredential.key(binding.token);
    }

    synchronized void passwordChanged(long userId, Events peer) {
        var binding = sockets.get(peer);
        // Leave the socket open long enough for the router to return the successful response.
        if (binding != null && binding.user == userId) disconnected(peer);
    }

    synchronized void disconnected(Events peer) {
        retiring.remove(peer);
        var old = sockets.remove(peer);
        if (old != null && users.remove(old.user, old)) changed(old.user, false);
    }

    synchronized void expire() {
        for (var binding : List.copyOf(users.values())) {
            if (expired(binding.seen, clock.instant(), timeout)) {
                disconnected(binding.peer);
                binding.peer.disconnect();
            }
        }
    }

    static boolean expired(Instant seen, Instant now, Duration timeout) {
        return !now.isBefore(seen.plus(timeout));
    }

    private void changed(long user, boolean online) {
        if (notifications.isShutdown()) return;
        notifications.execute(() -> {
            try {
                var event = Protocol.object().put("userId", user).put("online", online);
                for (long id : presence.visibleFriends(user).keySet()) {
                    Binding recipient;
                    synchronized (this) { recipient = users.get(id); }
                    if (recipient != null) {
                        try {
                            auth.requireUserId(recipient.token);
                            recipient.peer.send("PRESENCE_CHANGED", event);
                        } catch (IOException ignored) { /* Reader or heartbeat handles disconnection. */ }
                    }
                }
            } catch (SQLException failure) {
                LoggerFactory.getLogger(ServerSessionManager.class).warn("Presence lookup failed ({})", failure.getSQLState());
            }
        });
    }

    ObjectNode onlineFriends(long user) throws Protocol.Failure {
        var result = Protocol.object();
        var list = result.putArray("onlineFriends");
        try {
            var friends = presence.visibleFriends(user);
            synchronized (this) {
                friends.forEach((id, name) -> {
                    if (users.containsKey(id)) list.addObject().put("userId", id).put("username", name);
                });
            }
        } catch (SQLException failure) {
            throw new Protocol.Failure("DATABASE", "Không thể tải danh sách bạn bè online.");
        }
        return result;
    }

    ObjectNode friends(long user) throws Protocol.Failure {
        var result = Protocol.object();
        var list = result.putArray("friends");
        try {
            var friends = presence.friends(user);
            synchronized (this) {
                friends.forEach(friend -> list.addObject()
                        .put("userId", friend.userId())
                        .put("username", friend.username())
                        .put("fullName", friend.fullName())
                        .put("online", users.containsKey(friend.userId())));
            }
        } catch (SQLException failure) {
            throw new Protocol.Failure("DATABASE", "Không thể tải danh sách bạn bè.");
        }
        return result;
    }

    void friendshipChanged(long first, long second) {
        try {
            notifications.execute(() -> {
                for (long user : new long[]{first, second}) {
                    Binding recipient;
                    synchronized (this) { recipient = users.get(user); }
                    if (recipient == null) continue;
                    try {
                        auth.requireUserId(recipient.token);
                        // The client reloads its authorized view of the relationship.
                        recipient.peer.send("FRIENDSHIP_CHANGED", Protocol.object());
                    } catch (IOException ignored) { /* Reader or heartbeat handles disconnection. */ }
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) { /* Server stopping. */ }
    }

    void groupChanged(long conversationId, String change, long changedUserId) {
        try {
            notifications.execute(() -> {
                try {
                    var payload = Protocol.object().put("conversationId", conversationId)
                            .put("change", change).put("userId", changedUserId);
                    var recipients = new HashSet<>(presence.activeGroupMembers(conversationId));
                    if ("REMOVE".equals(change) || "LEFT".equals(change)) {
                        // The departing member is already absent from the active membership query.
                        recipients.add(changedUserId);
                    }
                    for (long userId : recipients) {
                        Binding recipient;
                        synchronized (this) { recipient = users.get(userId); }
                        if (recipient != null) {
                            try {
                                authorize(recipient.peer, false);
                                recipient.peer.send("GROUP_CHANGED", payload);
                            } catch (IOException ignored) { /* Recipient disconnected or session expired. */ }
                        }
                    }
                } catch (SQLException failure) {
                    LoggerFactory.getLogger(ServerSessionManager.class).warn("Group event lookup failed ({})", failure.getSQLState());
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) { /* Server stopping. */ }
    }

    void chatMessage(List<Long> recipients, com.chatapp.user.repository.MessageDao.Row row, ChatService chat) {
        if (notifications.isShutdown() || recipients == null) return;
        try {
            notifications.execute(() -> {
                for (long user : recipients) {
                    Binding recipient;
                    synchronized (this) { recipient = users.get(user); }
                    if (recipient == null) continue; // Offline recipients recover from PostgreSQL.
                    try {
                        authorize(recipient.peer, false);
                        chat.checkAccess(user, SessionCredential.key(recipient.token), row.conversationId());
                        recipient.peer.send("CHAT_MESSAGE", DirectMessageHandler.packet(row));
                    } catch (Exception ignored) {
                        // Delivery is best effort; never undo a committed message or fail its ACK.
                    }
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) { /* Server stopping. */ }
    }

    private void retire(Events peer, String reason) {
        // Control messages must not wait behind slow presence broadcasts.
        retiring.add(peer);
        Thread.startVirtualThread(() -> dismiss(peer, reason));
    }

    private static void dismiss(Events peer, String reason) {
        try { peer.send(reason, Protocol.object()); }
        catch (IOException ignored) { /* Peer may already be gone. */ }
        finally { peer.disconnect(); }
    }

    @Override public void close() {
        accountChanges.close();
        synchronized (this) {
            timer.shutdownNow();
            sockets.clear();
            users.clear();
            retiring.clear();
            notifications.shutdown();
        }
        try {
            if (!notifications.awaitTermination(3, TimeUnit.SECONDS)) notifications.shutdownNow();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            notifications.shutdownNow();
        }
    }
}
