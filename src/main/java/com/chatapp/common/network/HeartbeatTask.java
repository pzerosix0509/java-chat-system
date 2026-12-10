package com.chatapp.common.network;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Session-owned transport. Only the single worker can install a replacement socket. */
public final class HeartbeatTask implements AutoCloseable {
    public enum State {
        ONLINE("Đã kết nối."), RECONNECTING("Đang kết nối lại…"),
        REPLACED("Tài khoản đã đăng nhập trên thiết bị khác."),
        INVALID("Phiên đã hết hạn hoặc bị thu hồi."),
        UNAVAILABLE("Không thể kết nối lại. Vui lòng đăng nhập lại.");
        private final String message;
        State(String message) { this.message = message; }
        public String message() { return message; }
    }
    private final String host;
    private final int port;
    private final String token;
    private final Duration timeout;
    private final long interval;
    private final ScheduledExecutorService loop = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());
    private final CopyOnWriteArrayList<Consumer<ObjectNode>> events = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<State>> observers = new CopyOnWriteArrayList<>();
    private volatile ChatClient socket;
    private volatile State state = State.ONLINE;
    private volatile boolean closed;
    private int failures;

    public HeartbeatTask(ChatClient initial, String host, int port, String token, Duration timeout, int seconds) {
        this.host = host;
        this.port = port;
        this.token = token;
        this.timeout = timeout;
        interval = seconds;
        socket = initial;
        subscribe(initial);
        schedule(0);
    }

    public String identityScope() {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((host+":"+port).getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch(java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private void subscribe(ChatClient client) {
        client.onEvent(packet -> enqueue(() -> {
            if (client != socket) return;
            switch (packet.path("event").asText()) {
                case "SESSION_REPLACED" -> finish(State.REPLACED);
                case "SESSION_REVOKED" -> finish(State.INVALID);
                default -> events.forEach(listener -> listener.accept(packet));
            }
        }));
        client.onDisconnect(() -> enqueue(() -> {
            if (client == socket) lost();
        }));
    }

    private void enqueue(Runnable task) {
        try { loop.execute(task); } catch (RejectedExecutionException ignored) { /* closed */ }
    }

    private ScheduledFuture<?> scheduled;
    private void schedule(long seconds) {
        if (closed) return;
        if (scheduled != null) scheduled.cancel(false);
        try { scheduled = loop.schedule(this::tick, seconds, TimeUnit.SECONDS); }
        catch (RejectedExecutionException ignored) { /* closed */ }
    }

    private void tick() {
        try {
            if (socket == null) {
                var next = new ChatClient(host, port, timeout);
                try {
                    subscribe(next);
                    next.request("AUTH_RESUME", Protocol.object().put("sessionToken", token), timeout).join();
                    synchronized (this) {
                        if (closed) { next.close(); return; }
                        socket = next;
                    }
                } catch (RuntimeException failure) {
                    next.close();
                    throw failure;
                }
            }
            socket.request("HEARTBEAT", Protocol.object(), timeout).join();
            failures = 0;
            publish(State.ONLINE);
            schedule(interval);
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof Protocol.Failure remote && "INVALID_SESSION".equals(remote.code()))
                finish(State.INVALID);
            else lost();
        } catch (IOException failure) {
            lost();
        }
    }

    private void lost() {
        if (closed) return;
        var old = socket;
        socket = null;
        if (old != null) old.close();
        if (++failures > 5) { finish(State.UNAVAILABLE); return; }
        publish(State.RECONNECTING);
        schedule(backoff(failures));
    }

    static long backoff(int attempt) { return 1L << Math.min(4, attempt - 1); }

    private synchronized void publish(State next) {
        if (state == next) return;
        state = next;
        observers.forEach(listener -> listener.accept(next));
    }

    private void finish(State next) {
        publish(next);
        close();
    }

    public synchronized AutoCloseable observe(Consumer<State> listener) {
        observers.add(listener);
        listener.accept(state);
        return () -> observers.remove(listener);
    }

    public AutoCloseable onEvent(Consumer<ObjectNode> listener) {
        events.add(listener);
        return () -> events.remove(listener);
    }

    public CompletableFuture<ObjectNode> request(String type, ObjectNode payload) {
        return request(type, payload, timeout);
    }

    public CompletableFuture<ObjectNode> request(String type, ObjectNode payload, Duration requestTimeout) {
        var client = socket;
        if (closed || client == null) return CompletableFuture.failedFuture(new IOException("Mất kết nối."));
        return client.request(type, payload, requestTimeout);
    }

    @Override public synchronized void close() {
        closed = true;
        loop.shutdownNow();
        if (socket != null) socket.close();
        events.clear();
        observers.clear();
    }
}
