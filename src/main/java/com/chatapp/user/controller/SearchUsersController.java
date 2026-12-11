package com.chatapp.user.controller;

import com.chatapp.common.constant.FriendRelationship;
import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.component.UserDialogs;
import com.chatapp.user.service.SearchService;
import com.chatapp.user.service.FriendRequestService;
import com.chatapp.user.service.BlockService;
import com.chatapp.user.session.UserSession;
import com.chatapp.user.UserApp;
import java.util.concurrent.CompletionException;
import java.util.Set;
import java.util.HashSet;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.Alert;

/** JavaFX screen for searching users through the authenticated session. */
public class SearchUsersController implements AutoCloseable {
    private static final int PAGE_SIZE = 27;

    @FXML private TextField searchField;
    @FXML private Button searchButton;
    @FXML private Button clearButton;
    @FXML private Button previousPageButton;
    @FXML private Button nextPageButton;
    @FXML private Button blockButton;
    @FXML private Button requestButton;
    @FXML private Label statusLabel;
    @FXML private Label pageLabel;
    @FXML private TableView<SearchService.UserResult> usersTable;
    @FXML private TableColumn<SearchService.UserResult, String> usernameColumn;
    @FXML private TableColumn<SearchService.UserResult, String> fullNameColumn;
    @FXML private TableColumn<SearchService.UserResult, String> statusColumn;

    private final UserSession session = UserSession.instance();
    private SearchService search;
    private BlockService blocks;
    private FriendRequestService requests;
    private boolean changing;
    private boolean closed;
    private com.chatapp.user.service.PresenceService presence;
    private AutoCloseable presenceSubscription;
    private Set<Long> onlineFriendIds = Set.of();
    private String keyword = "";
    private int page;
    private long requestVersion;
    private boolean hasNext;
    private java.util.function.LongConsumer openChat = id -> {};
    public void setOpenChat(java.util.function.LongConsumer action) { openChat = action; }
    private Consumer<String> createGroup = username -> { };

    @FXML
    private void initialize() {
        usernameColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper("@" + cell.getValue().username()));
        fullNameColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().fullName()));
        statusColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(
                switch (cell.getValue().relationship()) {
                    case FRIEND -> onlineFriendIds.contains(cell.getValue().userId()) ? "Bạn bè · Online" : "Bạn bè · Offline";
                    case OUTGOING -> "Đã gửi lời mời";
                    case INCOMING -> "Đã nhận lời mời";
                    case NONE -> "Chưa kết bạn";
                }));
        previousPageButton.setDisable(true);
        nextPageButton.setDisable(true);
        pageLabel.setText("");
        usersTable.getSelectionModel().selectedItemProperty().addListener((observable, oldValue, newValue) ->
                updateActions());
        updateActions();
    }

    /** Called by MainLayoutController after this route is loaded. */
    public void onShow() {
        HeartbeatTask transport = session.transport();
        if (transport == null) {
            search = null;
            statusLabel.setText("Phiên đăng nhập không còn hiệu lực.");
            return;
        }
        search = new SearchService(transport);
        requests = new FriendRequestService(transport);
        presence = new com.chatapp.user.service.PresenceService(transport);
        blocks = UserApp.instance() == null
                ? new BlockService(transport)
                : UserApp.instance().blockService();
        statusLabel.setText("");
        if (presenceSubscription == null) {
            presenceSubscription = FriendRequestService.watch(transport, () -> Platform.runLater(() -> {
                refreshPresence();
                if (!keyword.isEmpty()) requestPage();
            }), () -> Platform.runLater(this::refreshPresence));
        }
        searchField.requestFocus();
    }

    public void setCreateGroup(Consumer<String> createGroup) {
        this.createGroup = createGroup == null ? username -> { } : createGroup;
    }

    @FXML
    private void handleSearch() {
        String value = searchField.getText() == null ? "" : searchField.getText().strip();
        if (value.isEmpty()) {
            statusLabel.setText("Vui lòng nhập tên đăng nhập hoặc họ tên.");
            return;
        }
        keyword = value;
        page = 0;
        requestPage();
    }

    @FXML
    private void handleClear() {
        requestVersion++;
        keyword = "";
        page = 0;
        searchField.clear();
        usersTable.setItems(FXCollections.observableArrayList());
        statusLabel.setText("");
        pageLabel.setText("");
        previousPageButton.setDisable(true);
        nextPageButton.setDisable(true);
    }

    @FXML
    private void handlePreviousPage() {
        if (page > 0 && search != null) {
            page--;
            requestPage();
        }
    }

    @FXML
    private void handleNextPage() {
        if (hasNext && search != null) {
            page++;
            requestPage();
        }
    }

    @FXML
    private void handleBlock() {
        SearchService.UserResult selected = usersTable.getSelectionModel().getSelectedItem();
        if (selected == null || blocks == null || changing) return;

        Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
        confirmation.setTitle("Block người dùng");
        confirmation.setHeaderText("Block @" + selected.username() + "?");
        confirmation.setContentText("Người dùng này sẽ không còn xuất hiện trong kết quả tìm kiếm của bạn.");
        UserDialogs.styleDanger(confirmation);
        confirmation.showAndWait().filter(button -> button == javafx.scene.control.ButtonType.OK)
                .ifPresent(button -> change(blocks.blockUser(selected.userId())));
    }

    @FXML
    private void handleRequestFriend() {
        var selected = usersTable.getSelectionModel().getSelectedItem();
        if (selected != null && requests != null && !changing && selected.relationship() == FriendRelationship.NONE) {
            change(requests.send(selected.userId()));
        }
    }

    private void change(java.util.concurrent.CompletableFuture<Void> operation) {
        changing = true;
        updateActions();
        operation.whenCompleteAsync((ignored, failure) -> {
            if (closed) return;
            changing = false;
            if (failure == null) {
                usersTable.getSelectionModel().clearSelection();
                if (!keyword.isEmpty()) requestPage();
            } else {
                statusLabel.setText(AuthFailure.message(failure));
            }
            updateActions();
        }, Platform::runLater);
    }

    private void updateActions() {
        var selected = usersTable.getSelectionModel().getSelectedItem();
        blockButton.setDisable(changing || selected == null);
        requestButton.setDisable(changing || selected == null || selected.relationship() != FriendRelationship.NONE);
    }

    @FXML
    private void handleChat() {
        var selected = usersTable.getSelectionModel().getSelectedItem();
        if (selected == null) statusLabel.setText("Hãy chọn người dùng để mở chat.");
        else openChat.accept(selected.userId());
    }

    @FXML
    private void handleCreateGroup() {
        var selected = usersTable.getSelectionModel().getSelectedItem();
        if (selected == null) statusLabel.setText("Hãy chọn một người dùng để thêm vào nhóm.");
        else createGroup.accept(selected.username());
    }

    private void requestPage() {
        if (closed) return;
        if (search == null) {
            onShow();
            if (search == null) return;
        }

        long version = ++requestVersion;
        setLoading(true);
        search.searchUsers(keyword, page, PAGE_SIZE).whenCompleteAsync((result, failure) -> {
            if (closed || version != requestVersion) return;
            setLoading(false);
            if (failure != null) {
                Throwable cause = unwrap(failure);
                if (cause instanceof AuthFailure authFailure
                        && "INVALID_SESSION".equals(authFailure.code())) {
                    session.clear();
                    return;
                }
                statusLabel.setText(AuthFailure.message(failure));
                return;
            }

            if (result.users().isEmpty() && page > 0) {
                page--;
                requestPage();
                return;
            }
            usersTable.setItems(FXCollections.observableArrayList(result.users()));
            usersTable.refresh();
            updateActions();
            hasNext = result.hasNext();
            pageLabel.setText("Trang " + (result.page() + 1)
                    + " · " + result.users().size() + "/" + result.total());
            statusLabel.setText(result.users().isEmpty() ? "Không tìm thấy người dùng." : "");
            previousPageButton.setDisable(result.page() == 0);
            nextPageButton.setDisable(!result.hasNext());
        }, Platform::runLater);
    }

    private void setLoading(boolean loading) {
        searchButton.setDisable(loading);
        clearButton.setDisable(loading);
        previousPageButton.setDisable(loading || page == 0);
        nextPageButton.setDisable(loading || !hasNext);
        statusLabel.setText(loading ? "Đang tìm kiếm…" : statusLabel.getText());
    }

    private void refreshPresence() {
        if (closed || presence == null) return;
        presence.onlineFriendIds().whenCompleteAsync((ids, failure) -> {
            if (!closed && failure == null) {
                onlineFriendIds = new HashSet<>(ids);
                usersTable.refresh();
            }
        }, Platform::runLater);
    }

    @Override public void close() {
        closed = true;
        if (presenceSubscription != null) {
            try { presenceSubscription.close(); } catch (Exception ignored) { }
            presenceSubscription = null;
        }
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }
}
