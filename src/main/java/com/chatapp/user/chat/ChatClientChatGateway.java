package com.chatapp.user.chat;

import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.user.session.UserSession;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.model.ChatMessageView.DeliveryState;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * ChatGateway over the shared TCP/JSON protocol. Uses the authenticated
 * heartbeat transport; the JavaFX controller only sees futures and listener calls.
 */
public final class ChatClientChatGateway implements ChatGateway {

    static final String SEND_TYPE = DomainRequest.CHAT_SEND.name();
    static final String HISTORY_TYPE = DomainRequest.CHAT_HISTORY.name();
    static final String MESSAGE_EVENT = "CHAT_MESSAGE";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final List<Consumer<ChatMessageView>> listeners = new CopyOnWriteArrayList<>();
    private final HeartbeatTask transport;
    private final boolean encrypted;
    private final GroupCryptoClient crypto;
    private final long eventConversationId;
    private AutoCloseable subscription;
    private boolean eventBridgeRequested;

    public ChatClientChatGateway() {
        this(false, null, 0);
    }

    public ChatClientChatGateway(boolean encrypted, GroupCryptoClient crypto) {
        this(encrypted, crypto, 0);
    }

    public ChatClientChatGateway(long conversationId, GroupCryptoClient crypto) {
        this(true, crypto, conversationId);
    }

    private ChatClientChatGateway(boolean encrypted, GroupCryptoClient crypto, long eventConversationId) {
        this.encrypted = encrypted;
        this.crypto = crypto;
        this.eventConversationId = eventConversationId;
        transport = UserSession.instance().transport();
    }

    @Override
    public CompletableFuture<SendAck> send(
        String clientMessageId, long conversationId, String text
    ) {
        if(encrypted) {
            if(crypto==null)return CompletableFuture.failedFuture(new IllegalStateException("Cần mở khóa danh tính."));
            return crypto.encrypt(conversationId,clientMessageId,text).thenCompose(p -> exchange(SEND_TYPE,p))
                .thenApply(response -> parseAck(response,clientMessageId,text));
        }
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
            .thenCompose(response -> decodeHistory(response, conversationId));
    }

    @Override
    public CompletableFuture<List<ChatMessageView>> sync(long conversationId, Long afterMessageId, int limit) {
        var payload = Protocol.object().put("conversationId", conversationId).put("limit", limit);
        if (afterMessageId != null) payload.put("afterMessageId", afterMessageId);
        return exchange("CHAT_SYNC", payload).thenCompose(response -> decodeHistory(response, conversationId));
    }

    @Override
    public AutoCloseable onReconnect(Runnable listener) {
        if (transport == null) return () -> {};
        var disconnected = new AtomicBoolean();
        return transport.observe(state -> {
            if (state == HeartbeatTask.State.RECONNECTING) disconnected.set(true);
            if (state == HeartbeatTask.State.ONLINE && disconnected.getAndSet(false)) listener.run();
        });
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
        listeners.clear();
    }

    private synchronized void ensureEventBridge() {
        if (eventBridgeRequested || closed.get()) return;
        eventBridgeRequested = true;
        if (transport != null) subscription = transport.onEvent(event -> {
            if (!MESSAGE_EVENT.equals(event.path("event").asText()) || listeners.isEmpty()) return;
            var payload = event.path("payload");
            var messageNode = payload.has("message") ? payload.path("message") : payload;
            if (eventConversationId > 0 && messageNode.path("conversationId").asLong() != eventConversationId) return;
            if (encrypted != messageNode.hasNonNull("ciphertext")) return;
            decodeMessage(payload, 0L).thenAccept(message -> {
                if (!closed.get()) listeners.forEach(listener -> listener.accept(message));
            });
        });
    }

    @Override
    public CompletableFuture<Void> hide(long conversation, List<Long> ids) {
        var payload = Protocol.object().put("conversationId", conversation);
        var array = payload.putArray("messageIds");
        ids.forEach(array::add);
        return exchange("CHAT_HIDE", payload).thenApply(ignored -> null);
    }

    @Override
    public CompletableFuture<Void> clear(long conversation) {
        return exchange("CHAT_CLEAR", Protocol.object().put("conversationId", conversation)).thenApply(ignored -> null);
    }

    @Override
    public CompletableFuture<List<ChatMessageView>> search(Long conversation, String term, Long before, int limit) {
        var payload = Protocol.object().put("term", term).put("limit", limit);
        if (conversation != null) payload.put("conversationId", conversation);
        if (before != null) payload.put("beforeMessageId", before);
        return exchange("CHAT_SEARCH", payload).thenApply(response -> parseHistory(response, 0));
    }

    @Override
    public CompletableFuture<SearchPage> searchGlobally(String term, Long before, int limit, GroupCryptoClient identity) {
        if (identity == null) return ChatGateway.super.searchGlobally(term, before, limit, null);
        var payload = Protocol.object().put("term", term).put("limit", limit).put("includeEncrypted", true);
        if (before != null) payload.put("beforeMessageId", before);
        String needle = term.toLowerCase(Locale.ROOT);
        return exchange("CHAT_SEARCH", payload).thenCompose(response -> {
            var rows = response.path("result").path("messages");
            if (!rows.isArray()) throw new IllegalStateException("Kết quả tìm kiếm không hợp lệ.");
            if (rows.isEmpty()) return CompletableFuture.completedFuture(new SearchPage(List.of(), null));
            long cursor = rows.get(rows.size() - 1).path("messageId").asLong();
            if (cursor <= 0 || (before != null && cursor >= before)) {
                throw new IllegalStateException("Không thể tiếp tục tìm kiếm tin nhắn.");
            }
            var jobs = new ArrayList<CompletableFuture<ChatMessageView>>();
            for (JsonNode row : rows) {
                if (row.hasNonNull("ciphertext")) {
                    jobs.add(identity.decrypt(row).thenApply(plain -> {
                        var message = parseMessage(plain, 0);
                        return message.text().toLowerCase(Locale.ROOT).contains(needle) ? message : null;
                    }).exceptionally(error -> null));
                } else {
                    jobs.add(CompletableFuture.completedFuture(parseMessage(row, 0)));
                }
            }
            return CompletableFuture.allOf(jobs.toArray(CompletableFuture[]::new)).thenApply(ignored ->
                    new SearchPage(jobs.stream().map(CompletableFuture::join).filter(java.util.Objects::nonNull).toList(),
                            cursor));
        });
    }

    private CompletableFuture<ObjectNode> exchange(String type, ObjectNode payload) {
        if (closed.get()) return CompletableFuture.failedFuture(new IllegalStateException("Kết nối chat đã được đóng."));
        if (transport == null) return CompletableFuture.failedFuture(new IllegalStateException("Chưa đăng nhập."));
        return transport.request(type, payload).handle((response, failure) -> {
            if (failure != null) throw new IllegalStateException(failureMessage(failure));
            return response;
        });
    }

    private CompletableFuture<List<ChatMessageView>> decodeHistory(JsonNode response,long conversation) {
        var rows=response.path("result").path("messages");
        if(!rows.isArray())return CompletableFuture.failedFuture(new IllegalStateException("Lịch sử không hợp lệ."));
        var jobs=new ArrayList<CompletableFuture<ChatMessageView>>();
        rows.forEach(row -> jobs.add(decodeMessage(row,conversation)));
        return CompletableFuture.allOf(jobs.toArray(CompletableFuture[]::new)).thenApply(ignored -> jobs.stream().map(CompletableFuture::join).toList());
    }
    private CompletableFuture<ChatMessageView> decodeMessage(JsonNode row,long conversation) {
        var node=row.has("message")?row.path("message"):row;
        if(!node.hasNonNull("ciphertext")) {
            if(encrypted)return CompletableFuture.completedFuture(unreadable(node,conversation));
            return CompletableFuture.completedFuture(parseMessage(node,conversation));
        }
        if(crypto==null)return CompletableFuture.completedFuture(unreadable(node,conversation));
        return crypto.decrypt(node).thenApply(plain -> parseMessage(plain,conversation))
            .exceptionally(error -> unreadable(node,conversation));
    }
    private static ChatMessageView unreadable(JsonNode node,long conversation) {
        var safe=(ObjectNode)node.deepCopy();safe.remove("ciphertext");
        safe.put("text","[Không thể giải mã hoặc xác thực tin nhắn. Kiểm tra khóa danh tính.]");
        return parseMessage(safe, conversation, false);
    }

    static String failureMessage(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        if (cause instanceof Protocol.Failure remote) return remote.getMessage();
        if (cause instanceof TimeoutException || cause instanceof SocketTimeoutException)
            return "Server không phản hồi kịp thời.";
        return "Không thể kết nối đến server chat.";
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
        return parseMessage(node, fallbackConversationId, true);
    }

    private static ChatMessageView parseMessage(JsonNode node, long fallbackConversationId, boolean readable) {
        JsonNode message = node.has("message") ? node.path("message") : node;
        if(message.hasNonNull("ciphertext"))return unreadable(message,fallbackConversationId);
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
            message.has("text") ? message.path("text").asText("") : message.path("content").asText(""),
            instantOrEpoch(firstText(message, "createdAt", "sentAt")),
            DeliveryState.SENT,
            firstText(message, "senderUsername"),
            readable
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
