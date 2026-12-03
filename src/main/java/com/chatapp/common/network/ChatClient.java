package com.chatapp.common.network;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.net.*;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Persistent connection. Connect on a worker thread; requests return immediately. */
public final class ChatClient implements AutoCloseable {
    private final Socket socket = new Socket();
    private final CompletableFuture<Void> disconnected = new CompletableFuture<>();

    public void onDisconnect(Runnable listener) { disconnected.thenRun(listener); }
    private final ConcurrentMap<String, CompletableFuture<ObjectNode>> pending = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Consumer<ObjectNode>> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());
    private final ExecutorService callbacks = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());

    public ChatClient(String host, int port, Duration connectTimeout) throws IOException {
        try {
            socket.connect(new InetSocketAddress(host, port), Math.toIntExact(timeoutMillis(connectTimeout)));
            Thread.startVirtualThread(this::receive);
        } catch (IOException | RuntimeException ex) {
            close();
            throw ex;
        }
    }

    private static long timeoutMillis(Duration timeout) {
        long millis = timeout.toMillis();
        if (millis < 1) throw new IllegalArgumentException("Timeout must be at least 1 ms");
        return millis;
    }

    public AutoCloseable onEvent(Consumer<ObjectNode> listener) {
        listeners.add(java.util.Objects.requireNonNull(listener));
        return () -> listeners.remove(listener);
    }

    public synchronized CompletableFuture<ObjectNode> request(String type, ObjectNode payload, Duration timeout) {
        long millis = timeoutMillis(timeout);
        if (socket.isClosed()) return CompletableFuture.failedFuture(new EOFException("Connection closed"));
        String id = UUID.randomUUID().toString();
        var packet = Protocol.request(type, id, payload.deepCopy());
        var result = new CompletableFuture<ObjectNode>();
        pending.put(id, result);
        result.whenComplete((value, failure) -> pending.remove(id, result));
        result.orTimeout(millis, TimeUnit.MILLISECONDS);
        writer.execute(() -> {
            if (result.isDone()) return;
            try {
                Protocol.write(socket.getOutputStream(), packet);
            } catch (Protocol.Failure invalid) {
                result.completeExceptionally(invalid);
            } catch (IOException failure) {
                disconnect(failure);
            }
        });
        return result;
    }

    private void receive() {
        try {
            var input = new BufferedInputStream(socket.getInputStream());
            ObjectNode packet;
            while ((packet = Protocol.read(input)) != null) dispatch(packet);
            disconnect(new EOFException("Peer disconnected"));
        } catch (IOException failure) {
            disconnect(failure);
        }
    }

    private void dispatch(ObjectNode packet) throws IOException {
        Protocol.checkVersion(packet);
        if ("EVENT".equals(packet.path("type").asText())) {
            if (!packet.path("event").isTextual() || !packet.path("payload").isObject())
                throw new Protocol.Failure("MALFORMED", "Invalid event");
            synchronized (this) {
                if (!socket.isClosed()) for (var listener : listeners)
                    callbacks.execute(() -> listener.accept(packet.deepCopy()));
            }
            return;
        }
        if (!"RESPONSE".equals(packet.path("type").asText()) || !packet.path("requestId").isTextual()
                || !packet.path("ok").isBoolean()) throw new Protocol.Failure("MALFORMED", "Invalid response");
        String id = packet.get("requestId").textValue();
        Protocol.Failure error = null;
        if (packet.get("ok").booleanValue() && packet.path("result").isObject()) {
            // Deliver after validation, outside the socket reader thread.
        } else if (!packet.get("ok").booleanValue() && packet.path("error").path("code").isTextual()
                && packet.path("error").path("message").isTextual()) {
            error = new Protocol.Failure(packet.get("error").get("code").textValue(),
                    packet.get("error").get("message").textValue());
        } else throw new Protocol.Failure("MALFORMED", "Invalid response body");
        var future = pending.remove(id);
        if (future == null) return; // Late response after timeout.
        var cause = error;
        Thread.startVirtualThread(() -> {
            if (cause == null) future.complete(packet);
            else future.completeExceptionally(cause);
        });
    }

    private void disconnect(IOException cause) {
        synchronized (this) {
            if (socket.isClosed()) return;
            try { socket.close(); } catch (IOException ignored) { }
            writer.shutdownNow();
            callbacks.execute(() -> disconnected.complete(null));
            callbacks.shutdown();
            listeners.clear();
        }
        pending.values().forEach(future -> future.completeExceptionally(cause));
    }

    public boolean isClosed() { return socket.isClosed(); }

    @Override public void close() { disconnect(new EOFException("Connection closed")); }
}
