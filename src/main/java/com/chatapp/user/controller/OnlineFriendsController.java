package com.chatapp.user.controller;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.service.FriendService;
import com.chatapp.user.service.FriendRequestService;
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
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;

/** Shows the online subset of the current user's friends. */
public final class OnlineFriendsController implements AutoCloseable {
    @FXML private TextField filterField;
    @FXML private Button refreshButton;
    @FXML private Label statusLabel;
    @FXML private TableView<FriendService.Friend> onlineFriendsTable;
    @FXML private TableColumn<FriendService.Friend, String> usernameColumn;
    @FXML private TableColumn<FriendService.Friend, String> fullNameColumn;
    @FXML private TableColumn<FriendService.Friend, String> statusColumn;

    private final UserSession session = UserSession.instance();
    private final ObservableList<FriendService.Friend> source = FXCollections.observableArrayList();
    private FilteredList<FriendService.Friend> filtered;
    private FriendService friends;
    private AutoCloseable presenceSubscription;
    private long requestVersion;
    private boolean closed;
    private java.util.function.LongConsumer openChat = id -> {};
    public void setOpenChat(java.util.function.LongConsumer action) { openChat = action; }
    private Consumer<String> createGroup = username -> { };

    @FXML
    private void initialize() {
        usernameColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper("@" + cell.getValue().username()));
        fullNameColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().fullName()));
        statusColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper("Online"));
        filtered = new FilteredList<>(source, friend -> true);
        onlineFriendsTable.setItems(filtered);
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
            Runnable refresh = () -> Platform.runLater(this::loadFriends);
            presenceSubscription = FriendRequestService.watch(transport, refresh, refresh);
        }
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
        var selected = onlineFriendsTable.getSelectionModel().getSelectedItem();
        if (selected == null) statusLabel.setText("Hãy chọn người dùng để mở chat.");
        else openChat.accept(selected.userId());
    }

    @FXML
    private void handleCreateGroup() {
        var selected = onlineFriendsTable.getSelectionModel().getSelectedItem();
        if (selected == null) statusLabel.setText("Hãy chọn một người bạn để thêm vào nhóm.");
        else createGroup.accept(selected.username());
    }

    private void loadFriends() {
        if (closed) return;
        if (friends == null) {
            onShow();
            if (friends == null) return;
        }
        long version = ++requestVersion;
        refreshButton.setDisable(true);
        statusLabel.setText("Đang tải…");
        friends.listFriends().whenCompleteAsync((result, failure) -> {
            if (closed || version != requestVersion) return;
            refreshButton.setDisable(false);
            if (failure != null) {
                statusLabel.setText(AuthFailure.message(unwrap(failure)));
                return;
            }
            source.setAll(result.stream().filter(FriendService.Friend::online).toList());
            applyFilter(filterField.getText());
            statusLabel.setText(source.isEmpty() ? "Không có bạn bè đang online." : source.size() + " bạn đang online.");
        }, Platform::runLater);
    }

    private void applyFilter(String value) {
        String query = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        filtered.setPredicate(friend -> query.isEmpty()
                || friend.username().toLowerCase(Locale.ROOT).contains(query)
                || friend.fullName().toLowerCase(Locale.ROOT).contains(query));
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        return cause;
    }

    @Override public void close() {
        closed = true;
        if (presenceSubscription != null) {
            try { presenceSubscription.close(); } catch (Exception ignored) { }
            presenceSubscription = null;
        }
    }
}
