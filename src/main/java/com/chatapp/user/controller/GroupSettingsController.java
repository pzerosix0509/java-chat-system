package com.chatapp.user.controller;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.service.GroupService;
import com.chatapp.user.session.UserSession;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;

/** Group roster and membership actions, also used in the conversation sidebar. */
public final class GroupSettingsController {
    @FXML private TextField groupNameField;
    @FXML private TextField newMemberField;
    @FXML private TableView<GroupService.Member> membersTable;
    @FXML private TableColumn<GroupService.Member, String> usernameColumn;
    @FXML private TableColumn<GroupService.Member, String> roleColumn;
    @FXML private TableColumn<GroupService.Member, String> statusColumn;
    @FXML private Label encryptionLabel;
    @FXML private Button addButton;
    @FXML private Button promoteButton;
    @FXML private Button removeButton;
    @FXML private Button saveButton;
    @FXML private Button leaveButton;
    @FXML private Label statusLabel;

    private final UserSession session = UserSession.instance();
    private GroupService groups;
    private GroupService.Group group;
    private Consumer<List<GroupService.Member>> rosterChanged = members -> { };
    private Runnable groupUpdated = () -> { };
    private long membersVersion;
    private long groupVersion;
    private boolean loading;
    private boolean busy;
    private boolean closed;

    @FXML
    private void initialize() {
        usernameColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper("@" + cell.getValue().username()));
        usernameColumn.setCellFactory(column -> new TableCell<>() {
            @Override protected void updateItem(String username, boolean empty) {
                super.updateItem(username, empty);
                var row = getTableRow();
                var member = empty || row == null ? null : row.getItem();
                setText(empty ? null : username);
                setTooltip(member == null || member.fullName().isBlank() ? null : new Tooltip(member.fullName()));
            }
        });
        roleColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().role()));
        statusColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().online() ? "Online" : "Offline"));
        membersTable.getSelectionModel().selectedItemProperty().addListener((property, old, next) -> updatePermissions());
        encryptionLabel.managedProperty().bind(encryptionLabel.textProperty().isNotEmpty());
        updatePermissions();
    }

    void configure(GroupService groups, Consumer<List<GroupService.Member>> rosterChanged, Runnable groupUpdated) {
        this.groups = groups;
        this.rosterChanged = rosterChanged;
        this.groupUpdated = groupUpdated;
    }

    void setGroup(GroupService.Group group) {
        groupVersion++;
        membersVersion++;
        this.group = group;
        busy = false;
        loading = false;
        membersTable.getItems().clear();
        newMemberField.clear();
        groupNameField.setText(group == null ? "" : group.groupName());
        encryptionLabel.setText(group != null && group.encrypted() ? "Mã hóa đầu cuối" : "");
        statusLabel.setText("");
        updatePermissions();
    }

    void updateGroup(GroupService.Group latest) {
        if (group == null || group.conversationId() != latest.conversationId()) return;
        if (group.groupName().equals(groupNameField.getText())) groupNameField.setText(latest.groupName());
        group = latest;
        updatePermissions();
    }

    @FXML private void handleAdd() {
        if (addButton.isDisabled()) return;
        String username = newMemberField.getText().strip();
        if (username.isEmpty()) {
            statusLabel.setText("Nhập username thành viên.");
            return;
        }
        mutate(groups.addMember(group.conversationId(), username), newMemberField::clear);
    }

    @FXML private void handlePromote() {
        if (promoteButton.isDisabled()) return;
        var selected = membersTable.getSelectionModel().getSelectedItem();
        mutate(groups.promoteMember(group.conversationId(), selected.userId()), () -> { });
    }

    @FXML private void handleRemove() {
        if (removeButton.isDisabled()) return;
        var selected = membersTable.getSelectionModel().getSelectedItem();
        mutate(groups.removeMember(group.conversationId(), selected.userId()), () -> { });
    }

    @FXML private void handleSave() {
        if (saveButton.isDisabled()) return;
        mutate(groups.rename(group.conversationId(), groupNameField.getText()), groupUpdated);
    }

    @FXML private void handleLeave() {
        if (leaveButton.isDisabled()) return;
        mutate(groups.leave(group.conversationId()), () -> {
            loseMembership();
            groupUpdated.run();
        });
    }

    private void mutate(CompletableFuture<Void> request, Runnable onSuccess) {
        long version = groupVersion;
        busy = true;
        updatePermissions();
        request.whenCompleteAsync((ignored, failure) -> {
            if (closed || version != groupVersion) return;
            busy = false;
            if (failure == null) {
                onSuccess.run();
                if (version == groupVersion) loadMembers();
            } else {
                statusLabel.setText(AuthFailure.message(failure));
                updatePermissions();
            }
        }, Platform::runLater);
    }

    void loadMembers() {
        if (closed || groups == null || group == null) return;
        long version = ++membersVersion;
        loading = true;
        updatePermissions();
        groups.listMembers(group.conversationId()).whenCompleteAsync((result, failure) -> {
            if (closed || version != membersVersion) return;
            loading = false;
            if (failure != null) {
                if (GroupService.membershipDenied(failure)) loseMembership();
                else {
                    statusLabel.setText(AuthFailure.message(failure));
                    // Wait for a confirmed roster before enabling membership actions again.
                    loading = true;
                    updatePermissions();
                }
                return;
            }
            if (result.stream().noneMatch(candidate -> candidate.userId() == currentUserId())) {
                loseMembership();
                return;
            }
            var selected = membersTable.getSelectionModel().getSelectedItem();
            membersTable.getItems().setAll(result);
            if (selected != null) {
                result.stream().filter(candidate -> candidate.userId() == selected.userId()).findFirst()
                        .ifPresent(membersTable.getSelectionModel()::select);
            }
            statusLabel.setText(result.size() + " thành viên");
            updatePermissions();
            rosterChanged.accept(result);
        }, Platform::runLater);
    }

    private long currentUserId() {
        return session.current().map(result -> result.userId()).orElse(-1L);
    }

    void loseMembership() {
        groupVersion++;
        membersVersion++;
        busy = false;
        loading = false;
        membersTable.getItems().clear();
        newMemberField.clear();
        statusLabel.setText("Bạn không còn là thành viên của nhóm này.");
        updatePermissions();
        rosterChanged.accept(List.of());
    }

    private void updatePermissions() {
        long userId = currentUserId();
        var current = membersTable.getItems().stream().filter(member -> member.userId() == userId)
                .findFirst().orElse(null);
        var selected = membersTable.getSelectionModel().getSelectedItem();
        boolean member = !busy && !loading && current != null;
        boolean admin = member && "ADMIN".equals(current.role());
        long creator = group == null ? 0 : group.creatorId();
        boolean other = selected != null && selected.userId() != userId;
        boolean lastAdmin = current != null && "ADMIN".equals(current.role())
                && membersTable.getItems().stream().filter(row -> "ADMIN".equals(row.role())).count() == 1;
        groupNameField.setDisable(!admin);
        newMemberField.setDisable(!admin);
        addButton.setDisable(!admin);
        promoteButton.setDisable(!admin || !other || "ADMIN".equals(selected.role()));
        removeButton.setDisable(!admin || !other || selected.userId() == creator);
        saveButton.setDisable(!admin);
        leaveButton.setDisable(!member || userId == creator || lastAdmin);
    }

    void close() {
        closed = true;
    }
}
