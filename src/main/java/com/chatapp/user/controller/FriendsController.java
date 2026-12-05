package com.chatapp.user.controller;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.service.FriendService;
import com.chatapp.user.session.UserSession;
import java.util.Locale;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.SelectionMode;

/** Lists all friends and keeps their online state in sync with presence events. */
public final class FriendsController implements AutoCloseable {
    @FXML private TextField filterField;
    @FXML private Button refreshButton;
    @FXML private Label onlineFriends;
    @FXML private Label statusLabel;
    @FXML private TableView<FriendService.Friend> friendsTable;
    @FXML private TableColumn<FriendService.Friend, String> usernameColumn;
    @FXML private TableColumn<FriendService.Friend, String> fullNameColumn;
    @FXML private TableColumn<FriendService.Friend, String> statusColumn;

    private final UserSession session = UserSession.instance();
    private final ObservableList<FriendService.Friend> source = FXCollections.observableArrayList();
    private FilteredList<FriendService.Friend> filtered;
    private FriendService friends;
    private AutoCloseable presenceSubscription;
    private long requestVersion;
    private java.util.function.LongConsumer openChat = id -> {};
    public void setOpenChat(java.util.function.LongConsumer action) { openChat = action; }
    private Consumer<String> createGroup = username -> { };

    @FXML
    private void initialize() {
        usernameColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper("@" + cell.getValue().username()));
        fullNameColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().fullName()));
        statusColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(status(cell.getValue().online())));
        statusColumn.setCellFactory(column -> new TableCell<>() {
            @Override protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty ? null : value);
                getStyleClass().removeAll("presence-online", "presence-offline");
                if (!empty) getStyleClass().add("Online".equals(value) ? "presence-online" : "presence-offline");
            }
        });
        filtered = new FilteredList<>(source, friend -> true);
        friendsTable.setItems(filtered);
        friendsTable.getSelectionModel().setSelectionMode(SelectionMode.SINGLE);
        filterField.textProperty().addListener((observable, oldValue, newValue) -> applyFilter(newValue));
    }

    public void onShow() {
        var transport = session.transport();
        if (transport == null) {
            friends = null;
            statusLabel.setText("Phiên đăng nhập không còn hiệu lực.");
            return;
        }
        friends = new FriendService(transport);
        if (presenceSubscription == null) {
            presenceSubscription = transport.onEvent(event -> {
                if ("PRESENCE_CHANGED".equals(event.path("event").asText())) {
                    Platform.runLater(this::loadFriends);
                }
            });
        }
        loadFriends();
    }

    public void setCreateGroup(Consumer<String> createGroup) {
        this.createGroup = createGroup == null ? username -> { } : createGroup;
    }

    @FXML
    private void handleRefresh() {
        loadFriends();
    }

    @FXML
    private void handleChat() {
        var selected = friendsTable.getSelectionModel().getSelectedItem();
        if (selected == null) statusLabel.setText("Hãy chọn người dùng để mở chat.");
        else openChat.accept(selected.userId());
    }

    @FXML
    private void handleCreateGroup() {
        var selected = friendsTable.getSelectionModel().getSelectedItem();
        if (selected == null) statusLabel.setText("Hãy chọn một người bạn để thêm vào nhóm.");
        else createGroup.accept(selected.username());
    }

    private void loadFriends() {
        if (friends == null) {
            onShow();
            if (friends == null) return;
        }
        long version = ++requestVersion;
        refreshButton.setDisable(true);
        statusLabel.setText("Đang tải danh sách bạn bè…");
        friends.listFriends().whenCompleteAsync((result, failure) -> {
            if (version != requestVersion) return;
            refreshButton.setDisable(false);
            if (failure != null) {
                statusLabel.setText(AuthFailure.message(unwrap(failure)));
                return;
            }
            source.setAll(result);
            applyFilter(filterField.getText());
            long online = result.stream().filter(FriendService.Friend::online).count();
            onlineFriends.setText(result.isEmpty()
                    ? "Bạn chưa có bạn bè."
                    : online + "/" + result.size() + " bạn đang online");
            statusLabel.setText(result.isEmpty() ? "Chưa có bạn bè." : "");
        }, Platform::runLater);
    }

    private void applyFilter(String value) {
        String query = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        if (filtered != null) {
            filtered.setPredicate(friend -> query.isEmpty()
                    || friend.username().toLowerCase(Locale.ROOT).contains(query)
                    || friend.fullName().toLowerCase(Locale.ROOT).contains(query));
        }
    }

    private static String status(boolean online) { return online ? "Online" : "Offline"; }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        return cause;
    }

    @Override public void close() {
        if (presenceSubscription != null) {
            try { presenceSubscription.close(); } catch (Exception ignored) { }
            presenceSubscription = null;
        }
    }
}
