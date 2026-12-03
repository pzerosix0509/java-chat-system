package com.chatapp.user.chat;

import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.user.session.UserSession;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.chatapp.common.config.AppConfig;
import com.chatapp.common.config.ConfigLoader;
import com.chatapp.common.network.ChatClient;
import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.model.ChatMessageView.DeliveryState;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * ChatGateway over the shared TCP/JSON protocol. All socket work happens on a
 * virtual thread; the JavaFX controller only sees futures and listener calls.
 */
public final class ChatClientChatGateway implements ChatGateway {

    static final String SEND_TYPE = DomainRequest.CHAT_SEND.name();
    static final String HISTORY_TYPE = DomainRequest.CHAT_HISTORY.name();
    static final String MESSAGE_EVENT = "CHAT_MESSAGE";

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(8);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Executor IO_EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

    private final String host;
    private final int port;
    private final Duration timeout;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final List<Consumer<ChatMessageView>> listeners = new CopyOnWriteArrayList<>();

    private ChatClient connection;
    private AutoCloseable subscription;
    private boolean eventBridgeRequested;
    private boolean useSession;
    private HeartbeatTask transport;

    public ChatClientChatGateway() {
        this(readHost(), readPort(), DEFAULT_TIMEOUT);
        useSession = true;
        transport = UserSession.instance().transport();
    }

    public ChatClientChatGateway(String host, int port, Duration timeout) {
        this.host = host;
        this.port = port;
        this.timeout = timeout;
    }

    private static String readHost() {
        return ConfigLoader.load().server().host();
    }

    private static int readPort() {
        AppConfig.Server server = ConfigLoader.load().server();
        return server.port();
    }

    @Override
    public CompletableFuture<SendAck> send(
        String clientMessageId, long conversationId, String text
    ) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("conversationId", conversationId);
        payload.put("clientMessageId", clientMessageId);
        payload.put("text", text);
        return exchange(SEND_TYPE, payload)
            .thenApply(response -> parseAck(response, clientMessageId, text));
    }

    @Override
    public CompletableFuture<List<ChatMessageView>> history(
        long conversationId, Long beforeMessageId, int limit
    ) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("conversationId", conversationId);
        if (beforeMessageId == null) {
            payload.putNull("beforeMessageId");
        } else {
            payload.put("beforeMessageId", beforeMessageId);
        }
        payload.put("limit", limit);
        return exchange(HISTORY_TYPE, payload)
            .thenApply(response -> parseHistory(response, conversationId));
    }

    @Override
    public AutoCloseable onMessage(Consumer<ChatMessageView> listener) {
        Consumer<ChatMessageView> registered = java.util.Objects.requireNonNull(listener);
        listeners.add(registered);
        ensureEventBridge();
        return () -> listeners.remove(registered);
    }

    @Override
    public void close() {
        closed.set(true);
        AutoCloseable oldSubscription = subscription;
        subscription = null;
        if (oldSubscription != null) {
            try {
                oldSubscription.close();
            } catch (Exception ignored) {
                // Closing the socket below is enough to detach all listeners.
            }
        }
        ChatClient oldConnection = connection;
        connection = null;
        if (oldConnection != null) {
            oldConnection.close();
        }
    }

    private void ensureEventBridge() {
        synchronized (this) {
            if (eventBridgeRequested) {
                return;
            }
            eventBridgeRequested = true;
            if (useSession) {
                if (transport != null) subscription = transport.onEvent(event -> {
                    if (MESSAGE_EVENT.equals(event.path("event").asText())) {
                        var message = parseMessage(event.path("payload"), 0L);
                        listeners.forEach(listener -> listener.accept(message));
                    }
                });
                return;
            }
        }
        IO_EXECUTOR.execute(() -> {
            try {
                ChatClient client = connection();
                AutoCloseable bridge = client.onEvent(event -> {
                    if (!MESSAGE_EVENT.equals(event.path("event").asText())) {
                        return;
                    }
                    ChatMessageView message = parseMessage(event.path("payload"), 0L);
                    listeners.forEach(listener -> listener.accept(message));
                });
                synchronized (this) {
                    subscription = bridge;
                    if (closed.get()) {
                        try {
                            bridge.close();
                        } catch (Exception ignored) {
                            // The connection is already being closed.
                        }
                    }
                }
            } catch (RuntimeException failure) {
                synchronized (this) {
                    eventBridgeRequested = false;
                }
            }
        });
    }

    private CompletableFuture<ObjectNode> exchange(String type, ObjectNode payload) {
        if (closed.get()) {
            return CompletableFuture.failedFuture(
                new IllegalStateException("Kết nối chat đã được đóng.")
            );
        }
        CompletableFuture<ObjectNode> responseFuture;
        if (useSession) {
            if (transport == null) return CompletableFuture.failedFuture(new IllegalStateException("Chưa đăng nhập."));
            responseFuture = transport.request(type, payload);
        } else {
            responseFuture = CompletableFuture.supplyAsync(this::connection, IO_EXECUTOR)
                .thenCompose(client -> client.request(type, payload, timeout));
        }
        return responseFuture.handle((response, failure) -> {
                if (failure == null) {
                    return response;
                }
                Throwable cause = failure;
                while (cause instanceof CompletionException && cause.getCause() != null) {
                    cause = cause.getCause();
                }
                if (cause instanceof Protocol.Failure remote) {
                    throw new IllegalStateException(remote.getMessage());
                }
                if (cause instanceof TimeoutException
                    || cause instanceof SocketTimeoutException) {
                    throw new IllegalStateException("Server không phản hồi kịp thời.");
                }
                throw new IllegalStateException("Không thể kết nối đến server chat.");
            });
    }

    private synchronized ChatClient connection() {
        if (closed.get()) {
            throw new IllegalStateException("Kết nối chat đã được đóng.");
        }
        try {
            if (connection == null || connection.isClosed()) {
                connection = new ChatClient(host, port, timeout);
            }
            return connection;
        } catch (IOException failure) {
            throw new CompletionException(failure);
        }
    }

    static SendAck parseAck(JsonNode response, String expectedClientId, String text) {
        JsonNode result = response.path("result");
        long messageId = result.path("messageId").asLong(0L);
        if (messageId <= 0) {
            throw new IllegalStateException("Server không trả về mã tin nhắn.");
        }
        String clientId = firstText(result, "clientMessageId");
        return new SendAck(
            messageId,
            clientId.isEmpty() ? expectedClientId : clientId,
            text,
            instantOrEpoch(firstText(result, "createdAt"))
        );
    }

    static List<ChatMessageView> parseHistory(JsonNode response, long conversationId) {
        JsonNode rows = response.path("result").path("messages");
        if (!rows.isArray()) {
            throw new IllegalStateException("Lịch sử tin nhắn không hợp lệ.");
        }
        List<ChatMessageView> messages = new ArrayList<>();
        for (JsonNode row : rows) {
            messages.add(parseMessage(row, conversationId));
        }
        return messages;
    }

    static ChatMessageView parseMessage(JsonNode node, long fallbackConversationId) {
        JsonNode message = node.has("message") ? node.path("message") : node;
        long conversationId = message.hasNonNull("conversationId")
            ? message.path("conversationId").asLong(fallbackConversationId)
            : fallbackConversationId;
        Long messageId = message.path("messageId").asLong(0L) > 0
            ? message.path("messageId").asLong()
            : null;
        String clientId = firstText(message, "clientMessageId");
        return new ChatMessageView(
            messageId,
            clientId.isEmpty() ? null : clientId,
            conversationId,
            message.path("senderId").asLong(0L),
            firstText(message, "text", "content"),
            instantOrEpoch(firstText(message, "createdAt", "sentAt")),
            DeliveryState.SENT
        );
    }

    private static String firstText(JsonNode node, String... names) {
        for (String name : names) {
            String value = node.path(name).asText("").strip();
            if (!value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    private static Instant instantOrEpoch(String value) {
        if (value.isEmpty()) {
            return Instant.EPOCH;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException failure) {
            return Instant.EPOCH;
        }
    }
}
