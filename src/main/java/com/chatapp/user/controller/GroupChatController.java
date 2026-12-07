package com.chatapp.user.controller;

import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.chat.ChatClientChatGateway;
import com.chatapp.user.chat.ChatGateway;
import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.service.GroupService;
import com.chatapp.user.session.UserSession;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;

/** Real-time group chat screen backed by the shared CHAT_* pipeline. */
public final class GroupChatController implements AutoCloseable {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM").withZone(ZoneId.systemDefault());

    @FXML private Label groupNameLabel;
    @FXML private Label membersLabel;
    @FXML private Label statusLabel;
    @FXML private Label hintLabel;
    @FXML private ListView<String> messagesList;
    @FXML private TextField messageField;
    @FXML private Button sendButton;

    private final UserSession session = UserSession.instance();
    private final ObservableList<String> rows = FXCollections.observableArrayList();
    private final List<ChatMessageView> messages = new ArrayList<>();
    private final Map<Long, String> names = new HashMap<>();
    private final ChatGateway gateway = new ChatClientChatGateway();
    private GroupService groups;
    private GroupService.Group group;
    private AutoCloseable subscription;
    private AutoCloseable groupEventSubscription;
    private boolean loading;
    private boolean removed;

    @FXML
    private void initialize() {
        messagesList.setItems(rows);
    }

    public void setGroup(GroupService.Group group) { this.group = group; }

    public void onShow() {
        var transport = session.transport();
        if (transport == null) { statusLabel.setText("Phiên đăng nhập không còn hiệu lực."); return; }
        groups = new GroupService(transport);
        if (group == null) { statusLabel.setText("Chưa chọn nhóm."); return; }
        groupNameLabel.setText(group.groupName());
        subscribe();
        refresh();
    }

    @FXML
    private void handleRefresh() { refresh(); }

    @FXML
    private void handleLoadMore() {
        if (group == null || loading || messages.isEmpty()) return;
        Long before = messages.get(0).messageId();
        if (before == null) { statusLabel.setText("Không thể tải thêm khi còn tin đang gửi."); return; }
        loadHistory(before, false);
    }

    @FXML
    private void handleSend() {
        if (group == null || removed) { statusLabel.setText("Bạn không còn trong nhóm này."); return; }
        String text = messageField.getText() == null ? "" : messageField.getText().strip();
        if (text.isEmpty()) return;
        long myId = session.current().map(result -> result.userId()).orElse(-1L);
        String clientId = UUID.randomUUID().toString();
        ChatMessageView pending = new ChatMessageView(null, clientId, group.conversationId(), myId, text, java.time.Instant.now(), ChatMessageView.DeliveryState.PENDING);
        upsert(pending);
        messageField.clear();
        gateway.send(clientId, group.conversationId(), text).whenCompleteAsync((ack, failure) -> {
            if (failure != null) {
                upsert(new ChatMessageView(null, clientId, group.conversationId(), myId, text, pending.createdAt(), ChatMessageView.DeliveryState.FAILED));
                statusLabel.setText("Gửi thất bại: " + AuthFailure.message(unwrap(failure)));
                return;
            }
            upsert(new ChatMessageView(ack.messageId(), ack.clientMessageId(), group.conversationId(), myId, ack.text(), ack.createdAt(), ChatMessageView.DeliveryState.SENT));
            statusLabel.setText("");
        }, Platform::runLater);
    }

    private void refresh() {
        if (group == null) return;
        loadMembers();
        loadHistory(null, true);
    }

    private void loadMembers() {
        groups.listMembers(group.conversationId()).whenCompleteAsync((result, failure) -> {
            if (failure != null) { statusLabel.setText(AuthFailure.message(unwrap(failure))); return; }
            names.clear();
            for (var member : result) names.put(member.userId(), member.username());
            long myId = session.current().map(r -> r.userId()).orElse(-1L);
            boolean stillMember = result.stream().anyMatch(member -> member.userId() == myId);
            if (!stillMember) {
                removed = true;
                sendButton.setDisable(true);
                messageField.setDisable(true);
                statusLabel.setText("Bạn đã bị xóa khỏi nhóm hoặc không còn là thành viên.");
            }
            membersLabel.setText("Thành viên (" + result.size() + "): " + String.join(", ", result.stream().map(m -> "@" + m.username() + (m.online() ? " (online)" : "")).toList()));
            render();
        }, Platform::runLater);
    }

    private void loadHistory(Long beforeMessageId, boolean replace) {
        if (group == null || loading) return;
        loading = true;
        statusLabel.setText("Đang tải tin nhắn...");
        gateway.history(group.conversationId(), beforeMessageId, 30).whenCompleteAsync((page, failure) -> {
            loading = false;
            if (failure != null) { statusLabel.setText(AuthFailure.message(unwrap(failure))); return; }
            if (replace) messages.clear();
            for (ChatMessageView message : page) upsert(message);
            statusLabel.setText(messages.isEmpty() ? "Chưa có tin nhắn." : "");
            render();
        }, Platform::runLater);
    }

    private void subscribe() {
        if (subscription != null) return;
        subscription = gateway.onMessage(message -> Platform.runLater(() -> {
            if (group == null || message.conversationId() != group.conversationId()) return;
            upsert(message);
            render();
        }));
        HeartbeatTask transport = session.transport();
        if (transport != null) {
            groupEventSubscription = transport.onEvent(event -> {
                if (!"GROUP_CHANGED".equals(event.path("event").asText())) return;
                var payload = event.path("payload");
                if (payload.path("conversationId").asLong() != (group == null ? -1 : group.conversationId())) return;
                Platform.runLater(() -> {
                    statusLabel.setText("Nhóm vừa được cập nhật (" + payload.path("change").asText("") + ").");
                    refresh();
                });
            });
        }
    }

    private void upsert(ChatMessageView message) {
        for (int i = 0; i < messages.size(); i++) {
            ChatMessageView existing = messages.get(i);
            if (same(existing, message)) { messages.set(i, merge(existing, message)); sortAndRender(); return; }
        }
        messages.add(message);
        sortAndRender();
    }

    private boolean same(ChatMessageView a, ChatMessageView b) {
        if (a.messageId() != null && a.messageId().equals(b.messageId())) return true;
        return a.clientMessageId() != null && a.clientMessageId().equals(b.clientMessageId());
    }

    private ChatMessageView merge(ChatMessageView existing, ChatMessageView incoming) {
        Long messageId = incoming.messageId() != null ? incoming.messageId() : existing.messageId();
        String clientId = incoming.clientMessageId() != null ? incoming.clientMessageId() : existing.clientMessageId();
        String text = incoming.text() == null || incoming.text().isBlank() ? existing.text() : incoming.text();
        java.time.Instant createdAt = incoming.createdAt() != null && !incoming.createdAt().equals(java.time.Instant.EPOCH) ? incoming.createdAt() : existing.createdAt();
        ChatMessageView.DeliveryState state = incoming.state() == ChatMessageView.DeliveryState.PENDING && existing.state() == ChatMessageView.DeliveryState.SENT
                ? existing.state() : incoming.state();
        return new ChatMessageView(messageId, clientId, incoming.conversationId(), incoming.senderId(), text, createdAt, state);
    }

    private void sortAndRender() {
        messages.sort(Comparator.comparing(ChatMessageView::createdAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(m -> m.messageId() == null ? Long.MAX_VALUE : m.messageId()));
        render();
    }

    private void render() {
        rows.clear();
        long myId = session.current().map(r -> r.userId()).orElse(-1L);
        for (ChatMessageView message : messages) {
            String who = message.senderId() == myId ? "Tôi" : "@" + names.getOrDefault(message.senderId(), String.valueOf(message.senderId()));
            String state = message.state() == ChatMessageView.DeliveryState.PENDING ? " (đang gửi)"
                    : message.state() == ChatMessageView.DeliveryState.FAILED ? " (gửi lỗi)" : "";
            rows.add("[" + TIME.format(message.createdAt()) + "] " + who + state + ": " + message.text());
        }
        if (!rows.isEmpty()) messagesList.scrollTo(rows.size() - 1);
    }

    @Override
    public void close() {
        try { if (subscription != null) subscription.close(); } catch (Exception ignored) { }
        try { if (groupEventSubscription != null) groupEventSubscription.close(); } catch (Exception ignored) { }
        gateway.close();
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        return cause == null ? failure : cause;
    }
}
