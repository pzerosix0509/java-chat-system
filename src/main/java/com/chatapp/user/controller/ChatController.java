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
import com.chatapp.user.service.ChatService;
import com.chatapp.user.session.UserSession;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.application.Platform;
import javafx.stage.Modality;
import javafx.stage.Stage;

/** Direct-message screen backed by the CHAT-01 conversation presenter. */
public class ChatController implements AutoCloseable {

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
    private Node groupConversationRow;

    @FXML private ListView<ChatService.Conversation> conversationList;
    private final java.util.List<AutoCloseable> subscriptions = new java.util.ArrayList<>();
    private boolean closed;
    private Stage profilePopup;
    private Stage spamReportPopup;
    @FXML private TextField searchInput;
    @FXML private javafx.scene.control.CheckBox searchAll;
    @FXML private ListView<ChatMessageView> searchResults;
    @FXML private Label searchStatus;
    @FXML private Button searchMore;
    private long searchVersion;
    private long conversationVersion;
    private Long searchCursor;
    private Long searchConversation;
    private String searchTerm;
    private boolean mutationBusy;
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
        messageList.getSelectionModel().setSelectionMode(javafx.scene.control.SelectionMode.MULTIPLE);
        searchResults.setCellFactory(list -> new javafx.scene.control.ListCell<>() {
            @Override protected void updateItem(ChatMessageView row, boolean empty) {
                super.updateItem(row,empty);
                setText(empty || row == null ? null : "#" + row.conversationId() + " · " + row.createdAt() + "\n" + row.text());
                setWrapText(true);
            }
        });
        searchResults.setOnMouseClicked(event -> { if (event.getClickCount()==2) openSearchResult(); });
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
                    String topic = event.path("event").asText();
                    if ("CHAT_MESSAGE".equals(topic) || "FRIENDSHIP_CHANGED".equals(topic)) {
                        Platform.runLater(this::refreshConversations);
                    }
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

    private void loadConversations(Long after, java.util.List<ChatService.Conversation> rows, long version) {
        var service = new ChatService(UserSession.instance().transport());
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
        conversationVersion++;
        presenter.openConversation(conversationId);
        items.setAll(presenter.messages());
        if (peerName != null) {
            peerName.setText("Hội thoại #" + conversationId);
        }
    }

    /** Called by search/history screens to scroll to a message outside the page. */
    public void jumpToMessage(long messageId) {
        long version = conversationVersion;
        presenter.jumpToMessage(messageId).whenComplete((index, error) -> Platform.runLater(() -> {
            if (closed || version != conversationVersion) return;
            if (error != null || index == null || index < 0) {
                conversationStatus.setText("Tin nhắn không còn hiển thị hoặc không tải được. Hãy tìm lại.");
            } else {
                // A pushed message/history refresh may have moved the index before this UI task.
                for (int current = 0; current < items.size(); current++) {
                    if (java.util.Objects.equals(items.get(current).messageId(), messageId)) {
                        messageList.scrollTo(current);
                        messageList.getSelectionModel().clearAndSelect(current);
                        messageList.requestFocus();
                        break;
                    }
                }
            }
        }));
    }

    @FXML private void searchMessages() {
        searchVersion++;
        searchResults.getItems().clear();
        searchTerm = searchInput.getText();
        searchConversation = searchAll.isSelected() ? null : presenter.conversationId();
        if (searchTerm == null || searchTerm.isBlank() || searchTerm.length()>4000
                || (searchConversation != null && searchConversation<=0)) {
            searchStatus.setText("Nhập chuỗi cần tìm và chọn hội thoại hoặc tất cả chat riêng.");
            searchMore.setDisable(true);
            return;
        }
        searchCursor = null;
        loadSearchPage();
    }

    @FXML private void loadSearchPage() {
        long version = searchVersion;
        searchMore.setDisable(true);
        searchStatus.setText("Đang tìm…");
        gateway.search(searchConversation,searchTerm,searchCursor,20).whenComplete((rows,error) -> Platform.runLater(() -> {
            if (closed || version!=searchVersion) return;
            if (error != null) { searchStatus.setText(com.chatapp.user.auth.AuthFailure.message(error)); return; }
            searchResults.getItems().addAll(rows);
            searchCursor = rows.isEmpty() ? searchCursor : rows.getLast().messageId();
            searchMore.setDisable(rows.isEmpty());
            searchStatus.setText(searchResults.getItems().size()+" kết quả · chỉ chat riêng, không tìm nhóm E2EE");
        }));
    }

    @FXML private void openSearchResult() {
        var row = searchResults.getSelectionModel().getSelectedItem();
        if (row == null) return;
        openConversation(row.conversationId());
        jumpToMessage(row.messageId());
    }

    @FXML private void hideSelected() {
        var ids = messageList.getSelectionModel().getSelectedItems().stream()
                .map(ChatMessageView::messageId).filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty() || ids.size()>100) { conversationStatus.setText("Chọn từ 1 đến 100 tin (Ctrl/Shift để chọn nhiều)."); return; }
        mutateHistory(false,ids);
    }

    @FXML private void clearHistory() { mutateHistory(true,java.util.List.of()); }

    private void mutateHistory(boolean clear, java.util.List<Long> ids) {
        long conversation = presenter.conversationId();
        if (mutationBusy || conversation<=0) return;
        if (presenter.messages().stream().anyMatch(row -> row.state()!=ChatMessageView.DeliveryState.SENT)) {
            conversationStatus.setText("Hãy gửi lại hoặc chờ các tin đang gửi trước khi xóa lịch sử."); return;
        }
        var dialog = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.CONFIRMATION,
                clear ? "Xóa toàn bộ lịch sử của bạn? Người còn lại vẫn thấy bản sao của họ."
                      : "Ẩn " + ids.size() + " tin khỏi lịch sử của bạn? Người còn lại vẫn thấy các tin này.",
                javafx.scene.control.ButtonType.OK, javafx.scene.control.ButtonType.CANCEL);
        if (dialog.showAndWait().orElse(javafx.scene.control.ButtonType.CANCEL)!=javafx.scene.control.ButtonType.OK) return;
        mutationBusy = true;
        messageInput.setDisable(true);
        sendButton.setDisable(true);
        var future = clear ? gateway.clear(conversation) : gateway.hide(conversation,ids);
        future.whenComplete((ignored,error) -> Platform.runLater(() -> {
            mutationBusy = false;
            if (closed) return;
            messageInput.setDisable(false);
            renderStatus();
            if (error != null) { conversationStatus.setText(com.chatapp.user.auth.AuthFailure.message(error)); return; }
            searchVersion++;
            searchResults.getItems().clear();
            searchMore.setDisable(true);
            searchStatus.setText("Lịch sử đã thay đổi; hãy tìm lại.");
            if (presenter.conversationId()==conversation) openConversation(conversation);
        }));
    }

    /** Detach socket listeners when the account changes or the app closes. */
    public void close() {
        if (closed) return;
        closed = true;
        if (profilePopup != null) {
            profilePopup.close();
        }
        if (spamReportPopup != null) {
            spamReportPopup.close();
        }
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
            close();
            items.clear();
            searchResults.getItems().clear();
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
            sendButton.setDisable(mutationBusy || presenter.conversationId() <= 0 || presenter.state() == ConversationPresenter.State.LOADING);
        }
    }

    @FXML
    private void openGroupChat() {
        navigate(UserRoute.GROUPS, groupConversationRow);
    }

    @FXML
    private void openProfile() {
        if (closed || profilePopup != null || messageList.getScene() == null
                || messageList.getScene().getWindow() == null) {
            return;
        }

        long conversationId = presenter.conversationId();
        if (conversationId <= 0) {
            conversationStatus.setText("Hãy chọn một hội thoại để xem hồ sơ.");
            return;
        }

        var peer = findPeer(conversationId);
        if (peer.isEmpty()) {
            conversationStatus.setText("Không tìm thấy người bên kia hội thoại. Hãy làm mới danh sách hội thoại.");
            return;
        }

        try {
            var loader = UserNavigator.createLoader(UserRoute.PROFILE.getFxmlPath());
            var scene = new Scene(loader.load(), 460, 460);
            scene.getStylesheets().setAll(messageList.getScene().getStylesheets());

            Stage popup = new Stage();
            popup.initOwner(messageList.getScene().getWindow());
            popup.initModality(Modality.WINDOW_MODAL);
            popup.setTitle("Hồ sơ @" + peer.get().username());
            popup.setScene(scene);
            popup.setOnHidden(event -> profilePopup = null);

            ProfileController controller = loader.getController();
            controller.onShowFriend(peer.get().peerId());
            profilePopup = popup;
            popup.show();
        } catch (IOException exception) {
            conversationStatus.setText("Không mở được hồ sơ: " + exception.getMessage());
        }
    }

    @FXML
    private void reportSpam() {
        if (closed || spamReportPopup != null || messageList.getScene() == null
                || messageList.getScene().getWindow() == null) {
            return;
        }

        long conversationId = presenter.conversationId();
        if (conversationId <= 0) {
            conversationStatus.setText("Hãy chọn một hội thoại để báo cáo spam.");
            return;
        }

        var peer = findPeer(conversationId).filter(row -> !row.username().isBlank());
        if (peer.isEmpty()) {
            conversationStatus.setText("Không tìm thấy người bên kia hội thoại. Hãy làm mới danh sách hội thoại.");
            return;
        }

        try {
            var loader = UserNavigator.createLoader(UserRoute.SPAM_REPORT.getFxmlPath());
            VBox form = loader.load();
            form.setPrefSize(500, VBox.USE_COMPUTED_SIZE);

            Stage popup = new Stage();
            popup.initOwner(messageList.getScene().getWindow());
            popup.initModality(Modality.WINDOW_MODAL);
            popup.setTitle("Báo cáo spam");
            popup.setScene(new Scene(form));
            popup.setOnHidden(event -> spamReportPopup = null);

            SpamReportController controller = loader.getController();
            controller.onShowForUser(peer.get().username());
            spamReportPopup = popup;
            popup.show();
        } catch (IOException exception) {
            conversationStatus.setText("Không mở được biểu mẫu báo cáo spam: " + exception.getMessage());
        }
    }

    private Optional<ChatService.Conversation> findPeer(long conversationId) {
        return conversationList.getItems().stream()
                .filter(row -> row.conversationId() == conversationId && row.peerId() > 0)
                .findFirst();
    }

    private void navigate(UserRoute route, Node source) {
        if (shellNavigation != null) { shellNavigation.accept(route); return; }
        if (source == null || source.getScene() == null) {
            return;
        }
        try {
            var window = source.getScene().getWindow();
            if (window instanceof Stage stage) {
                UserNavigator.show(stage, route);
            }
        } catch (IOException exception) {
            if (conversationStatus != null) {
                conversationStatus.setText("Không mở được màn hình: " + exception.getMessage());
            }
        }
    }
}
