package com.chatapp.user.controller;

import java.io.IOException;
import java.util.Optional;
import java.util.function.Consumer;

import com.chatapp.user.auth.AuthResult;
import com.chatapp.user.chat.ChatClientChatGateway;
import com.chatapp.user.chat.ChatGateway;
import com.chatapp.user.chat.ConversationPresenter;
import com.chatapp.user.chat.ConversationPresenter.Event;
import com.chatapp.user.component.MessageCell;
import com.chatapp.user.model.ChatMessageView;
import com.chatapp.user.navigation.UserNavigator;
import com.chatapp.user.navigation.UserRoute;
import com.chatapp.user.session.UserSession;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.application.Platform;

/** Direct-message screen backed by the CHAT-01 conversation presenter. */
public class ChatController {

    @FXML
    private ListView<ChatMessageView> messageList;
    @FXML
    private TextField messageInput;
    @FXML
    private Button sendButton;
    @FXML
    private Label conversationStatus;
    @FXML
    private Label peerName;
    @FXML
    private Button viewProfileButton;
    @FXML
    private Node groupConversationRow;

    @FXML private ListView<com.chatapp.user.service.ChatService.Conversation> conversationList;
    private final java.util.List<AutoCloseable> subscriptions = new java.util.ArrayList<>();
    private boolean closed;
    private long listVersion;
    private boolean updatingConversations;
    private final ChatGateway gateway;
    private Consumer<UserRoute> shellNavigation;

    void navigateWithinShell(Consumer<UserRoute> navigation) { shellNavigation = navigation; }
    private final ConversationPresenter presenter;
    private final ObservableList<ChatMessageView> items = FXCollections.observableArrayList();
    private final long openedUserId;
    private Consumer<Optional<AuthResult>> sessionListener;

    public ChatController() {
        this(new ChatClientChatGateway());
    }

    ChatController(ChatGateway gateway) {
        this.gateway = gateway;
        this.openedUserId = UserSession.instance().current().map(AuthResult::userId).orElse(0L);
        this.presenter = new ConversationPresenter(
            gateway,
            Platform::runLater,
            () -> UserSession.instance().current().map(AuthResult::userId).orElse(0L)
        );
    }

    @FXML
    private void initialize() {
        messageList.setItems(items);
        messageList.setCellFactory(list ->
            new MessageCell(UserSession.instance().current().map(auth -> auth.userId()).orElse(0L))
        );
        messageList.setOnMouseClicked(click -> {
            ChatMessageView selected = messageList.getSelectionModel().getSelectedItem();
            if (selected != null && selected.state() == ChatMessageView.DeliveryState.FAILED) {
                presenter.retry(selected.clientMessageId());
            }
        });
        presenter.addListener(this::onPresenterEvent);
        sessionListener = this::onSessionChanged;
        UserSession.instance().addListener(sessionListener);
        renderStatus();
        if (conversationList != null) {
            conversationList.getSelectionModel().selectedItemProperty().addListener((o, old, next) -> {
                if (!updatingConversations && next != null) { openConversation(next.conversationId()); peerName.setText("@" + next.username()); }
            });
            var transport = UserSession.instance().transport();
            if (transport != null) {
                subscriptions.add(transport.onEvent(event -> {
                    if ("CHAT_MESSAGE".equals(event.path("event").asText())) Platform.runLater(this::refreshConversations);
                }));
                subscriptions.add(transport.observe(state -> {
                    if (state == com.chatapp.common.network.HeartbeatTask.State.ONLINE) Platform.runLater(this::refreshConversations);
                }));
            }
            refreshConversations();
        }
    }

    @FXML private void loadOlder() { presenter.loadOlder(); }

    @FXML private void refreshConversations() {
        if (closed || conversationList == null || UserSession.instance().transport() == null) return;
        long version = ++listVersion;
        loadConversations(null, new java.util.ArrayList<>(), version);
    }

    private void loadConversations(Long after, java.util.List<com.chatapp.user.service.ChatService.Conversation> rows, long version) {
        var service = new com.chatapp.user.service.ChatService(UserSession.instance().transport());
        service.list(after).whenComplete((page, error) -> Platform.runLater(() -> {
            if (closed || version != listVersion) return;
            if (error != null) { conversationStatus.setText(com.chatapp.user.auth.AuthFailure.message(error)); return; }
            rows.addAll(page);
            if (page.size() == 100) { loadConversations(page.getLast().conversationId(), rows, version); return; }
            // Preserve the open presenter while replacing sidebar items.
            updatingConversations = true;
            try { conversationList.getItems().setAll(rows); }
            finally { updatingConversations = false; }
        }));
    }

    @FXML
    private void sendMessage() {
        presenter.send(messageInput.getText());
        messageInput.clear();
    }

    /** Called by friends/search screens once CHAT-01 supplies the conversation id. */
    public void openConversation(long conversationId) {
        presenter.openConversation(conversationId);
        if (peerName != null) {
            peerName.setText("Hội thoại #" + conversationId);
        }
    }

    /** Called by search/history screens to scroll to a message outside the page. */
    public void jumpToMessage(long messageId) {
        presenter.jumpToMessage(messageId).thenAccept(index -> Platform.runLater(() -> {
            if (index >= 0 && index < items.size()) {
                messageList.scrollTo(index);
                messageList.getSelectionModel().select(index);
            }
        }));
    }

    /** Detach socket listeners when the account changes or the app closes. */
    public void close() {
        if (closed) return;
        closed = true;
        for (var subscription : subscriptions) { try { subscription.close(); } catch (Exception ignored) { } }
        subscriptions.clear();
        if (sessionListener != null) {
            UserSession.instance().removeListener(sessionListener);
            sessionListener = null;
        }
        presenter.detach();
        gateway.close();
    }

    private void onSessionChanged(Optional<AuthResult> session) {
        long nextUserId = session.map(AuthResult::userId).orElse(0L);
        if (nextUserId != openedUserId) {
            presenter.detach();
        }
    }

    private void onPresenterEvent(Event event, String message) {
        switch (event) {
            case MESSAGES -> replaceMessages(false);
            case HISTORY -> replaceMessages(true);
            case STATE -> renderStatus();
            case ERROR -> { replaceMessages(false); renderStatus(); }
            default -> { }
        }
    }

    private void replaceMessages(boolean olderHistory) {
        int previousSize = items.size();
        ChatMessageView firstVisibleAnchor = olderHistory && !items.isEmpty() ? items.getFirst() : null;
        items.setAll(presenter.messages());
        if (presenter.state() == ConversationPresenter.State.ERROR && conversationStatus != null) {
            conversationStatus.setText(presenter.error());
        }
        if (firstVisibleAnchor != null) {
            int anchorIndex = items.indexOf(firstVisibleAnchor);
            if (anchorIndex >= 0) messageList.scrollTo(anchorIndex);
        } else if (previousSize > 0 && presenter.lastAddedCount() > 0) {
            messageList.scrollTo(previousSize);
        }
    }

    private void renderStatus() {
        if (conversationStatus == null) {
            return;
        }
        conversationStatus.setText(switch (presenter.state()) {
            case IDLE -> "Chưa mở hội thoại.";
            case LOADING -> "Đang tải tin nhắn…";
            case READY -> presenter.error() == null ? "Sẵn sàng" : presenter.error();
            case ERROR -> presenter.error();
        });
        if (sendButton != null) {
            sendButton.setDisable(presenter.conversationId() <= 0 || presenter.state() == ConversationPresenter.State.LOADING);
        }
    }

    @FXML
    private void openGroupChat() {
        navigate(UserRoute.GROUPS, groupConversationRow);
    }

    @FXML
    private void openProfile() {
        navigate(UserRoute.PROFILE, viewProfileButton);
    }

    private void navigate(UserRoute route, Node source) {
        if (shellNavigation != null) { shellNavigation.accept(route); return; }
        if (source == null || source.getScene() == null) {
            return;
        }
        try {
            var window = source.getScene().getWindow();
            if (window instanceof javafx.stage.Stage stage) {
                UserNavigator.show(stage, route);
            }
        } catch (IOException exception) {
            if (conversationStatus != null) {
                conversationStatus.setText("Không mở được màn hình: " + exception.getMessage());
            }
        }
    }
}
