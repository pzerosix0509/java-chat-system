package com.chatapp.user.controller;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.navigation.UserRoute;
import com.chatapp.user.service.GroupService;
import com.chatapp.user.session.UserSession;
import java.util.Locale;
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

/** Lists groups visible to the current user and opens group management screens. */
public final class GroupListController implements AutoCloseable {
    @FXML private TextField filterField;
    @FXML private Button refreshButton;
    @FXML private Button createButton;
    @FXML private Button openChatButton;
    @FXML private Button membersButton;
    @FXML private Button settingsButton;
    @FXML private Label statusLabel;
    @FXML private TableView<GroupService.Group> groupsTable;
    @FXML private TableColumn<GroupService.Group, String> nameColumn;
    @FXML private TableColumn<GroupService.Group, String> createdColumn;
    @FXML private TableColumn<GroupService.Group, Number> memberCountColumn;
    @FXML private TableColumn<GroupService.Group, String> roleColumn;

    private final UserSession session = UserSession.instance();
    private final ObservableList<GroupService.Group> source = FXCollections.observableArrayList();
    private FilteredList<GroupService.Group> filtered;
    private GroupService groups;
    private AutoCloseable groupChanges;
    private long loadVersion;
    private boolean closed;
    private Consumer<UserRoute> navigation = route -> { };
    private Consumer<GroupService.Group> openSettings = group -> { };
    private Consumer<GroupService.Group> openChat = group -> { };

    @FXML
    private void initialize() {
        nameColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().groupName()));
        createdColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().createdAt()));
        memberCountColumn.setCellValueFactory(cell -> new javafx.beans.property.ReadOnlyIntegerWrapper(cell.getValue().memberCount()));
        roleColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().role()));
        filtered = new FilteredList<>(source, group -> true);
        groupsTable.setItems(filtered);
        filterField.textProperty().addListener((observable, oldValue, newValue) -> filter(newValue));
        groupsTable.getSelectionModel().selectedItemProperty().addListener((observable, oldValue, newValue) -> {
            openChatButton.setDisable(newValue == null);
            membersButton.setDisable(newValue == null);
            settingsButton.setDisable(newValue == null);
        });
        openChatButton.setDisable(true);
        membersButton.setDisable(true);
        settingsButton.setDisable(true);
    }

    public void setNavigation(Consumer<UserRoute> navigation) { this.navigation = navigation == null ? route -> { } : navigation; }
    public void setOpenSettings(Consumer<GroupService.Group> openSettings) { this.openSettings = openSettings == null ? group -> { } : openSettings; }
    public void setOpenChat(Consumer<GroupService.Group> openChat) { this.openChat = openChat == null ? group -> { } : openChat; }

    public void onShow() {
        var transport = session.transport();
        if (transport == null) { statusLabel.setText("Phiên đăng nhập không còn hiệu lực."); return; }
        groups = new GroupService(transport);
        if (groupChanges == null) {
            long userId = session.current().map(result -> result.userId()).orElse(-1L);
            groupChanges = groups.observeChanges(change -> Platform.runLater(() -> {
                if (closed) return;
                if (change.endsMembership(userId)) {
                    source.removeIf(group -> group.conversationId() == change.conversationId());
                }
                loadGroups();
            }), () -> Platform.runLater(this::loadGroups));
        }
        loadGroups();
    }

    @FXML private void handleKeys() { com.chatapp.user.chat.CryptoUi.setup(statusLabel); }
    @FXML private void handleBackup() { com.chatapp.user.chat.CryptoUi.backup(statusLabel); }
    @FXML private void handleRefresh() { loadGroups(); }
    @FXML private void handleCreate() { navigation.accept(UserRoute.CREATE_GROUP); }
    @FXML private void handleOpenChat() {
        var selected = groupsTable.getSelectionModel().getSelectedItem();
        if (selected != null) openChat.accept(selected);
    }
    @FXML private void handleMembers() {
        var selected = groupsTable.getSelectionModel().getSelectedItem();
        if (selected != null) { openSettings.accept(selected); }
    }
    @FXML private void handleSettings() {
        var selected = groupsTable.getSelectionModel().getSelectedItem();
        if (selected != null) openSettings.accept(selected);
    }

    private void loadGroups() {
        if (closed || groups == null) return;
        long version = ++loadVersion;
        refreshButton.setDisable(true);
        statusLabel.setText("Đang tải nhóm…");
        groups.listGroups().whenCompleteAsync((result, failure) -> {
            if (closed || version != loadVersion) return;
            refreshButton.setDisable(false);
            if (failure != null) { statusLabel.setText(AuthFailure.message(failure)); return; }
            var selected = groupsTable.getSelectionModel().getSelectedItem();
            source.setAll(result);
            if (selected != null) {
                filtered.stream().filter(group -> group.conversationId() == selected.conversationId())
                        .findFirst().ifPresent(groupsTable.getSelectionModel()::select);
            }
            statusLabel.setText(result.isEmpty() ? "Chưa có nhóm chat." : result.size() + " nhóm chat.");
        }, Platform::runLater);
    }

    private void filter(String value) {
        String query = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        if (filtered != null) filtered.setPredicate(group -> query.isEmpty() || group.groupName().toLowerCase(Locale.ROOT).contains(query));
    }

    @Override
    public void close() throws Exception {
        closed = true;
        if (groupChanges != null) groupChanges.close();
    }
}
