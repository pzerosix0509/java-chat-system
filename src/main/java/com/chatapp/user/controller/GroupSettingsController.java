package com.chatapp.user.controller;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.service.GroupService;
import com.chatapp.user.session.UserSession;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;

/** Manages the name and active membership of a selected group. */
public final class GroupSettingsController implements AutoCloseable {
    @FXML private TextField groupNameField;
    @FXML private TextField newMemberField;
    @FXML private TableView<GroupService.Member> membersTable;
    @FXML private TableColumn<GroupService.Member, String> usernameColumn;
    @FXML private TableColumn<GroupService.Member, String> fullNameColumn;
    @FXML private TableColumn<GroupService.Member, String> roleColumn;
    @FXML private TableColumn<GroupService.Member, String> statusColumn;
    @FXML private CheckBox encryptedGroupCheckBox;
    @FXML private Button addButton;
    @FXML private Button promoteButton;
    @FXML private Button removeButton;
    @FXML private Button saveButton;
    @FXML private Button leaveButton;
    @FXML private Label statusLabel;

    private final UserSession session = UserSession.instance();
    private GroupService groups;
    private GroupService.Group group;
    private AutoCloseable groupChanges;
    private long membersVersion;
    private long nameVersion;
    private boolean member;
    private boolean closed;

    @FXML
    private void initialize() {
        usernameColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper("@" + cell.getValue().username()));
        fullNameColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().fullName()));
        roleColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().role()));
        statusColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().online() ? "Online" : "Offline"));
        setPermissions(false, false);
    }

    public void setGroup(GroupService.Group group) { this.group = group; if (groupNameField != null) renderGroup(); }

    public void onShow() {
        var transport = session.transport();
        if (transport == null) { statusLabel.setText("Phiên đăng nhập không còn hiệu lực."); return; }
        groups = new GroupService(transport);
        if (group == null) { statusLabel.setText("Chưa chọn nhóm."); return; }
        if (groupChanges == null) {
            groupChanges = groups.observeChanges(change -> Platform.runLater(() -> {
                if (closed || change.conversationId() != group.conversationId()) return;
                if (change.endsMembership(currentUserId())) loseMembership();
                if ("RENAMED".equals(change.type()) || !member) loadGroupName();
                if (!"RENAMED".equals(change.type()) || !member) loadMembers();
            }), () -> Platform.runLater(this::refresh));
        }
        refresh();
    }

    @FXML private void handleAdd() {
        if (addButton.isDisabled()) return;
        if (newMemberField.getText() == null || newMemberField.getText().isBlank()) {
            statusLabel.setText("Nhập username thành viên.");
            return;
        }
        groups.addMember(group.conversationId(), newMemberField.getText().strip()).whenCompleteAsync((ignored, failure) -> {
            if (closed || !member) return;
            if (failure == null) {
                newMemberField.clear();
                loadMembers();
            } else statusLabel.setText(AuthFailure.message(failure));
        }, Platform::runLater);
    }
    @FXML private void handlePromote() { changeSelected(true); }
    @FXML private void handleRemove() { changeSelected(false); }
    @FXML private void handleSave() {
        if (saveButton.isDisabled()) return;
        groups.rename(group.conversationId(), groupNameField.getText()).whenCompleteAsync((ignored, failure) -> {
            if (!closed && member) {
                statusLabel.setText(failure == null ? "Đã lưu tên nhóm." : AuthFailure.message(failure));
            }
        }, Platform::runLater);
    }
    @FXML private void handleLeave() {
        if (leaveButton.isDisabled()) return;
        groups.leave(group.conversationId()).whenCompleteAsync((ignored, failure) -> {
            if (closed) return;
            if (failure == null) {
                loseMembership();
                loadMembers();
            } else if (member) statusLabel.setText(AuthFailure.message(failure));
        }, Platform::runLater);
    }

    private void changeSelected(boolean promote) {
        if ((promote ? promoteButton : removeButton).isDisabled()) return;
        var selected = membersTable.getSelectionModel().getSelectedItem();
        if (selected == null) { statusLabel.setText("Chọn một thành viên trước."); return; }
        var request = promote ? groups.promoteMember(group.conversationId(), selected.userId()) : groups.removeMember(group.conversationId(), selected.userId());
        request.whenCompleteAsync((ignored, failure) -> {
            if (closed || !member) return;
            if (failure == null) loadMembers();
            else statusLabel.setText(AuthFailure.message(failure));
        }, Platform::runLater);
    }

    private void renderGroup() { groupNameField.setText(group.groupName()); encryptedGroupCheckBox.setSelected(group.encrypted()); encryptedGroupCheckBox.setDisable(true); }

    private void refresh() {
        if (closed) return;
        loadGroupName();
        loadMembers();
    }

    private void loadGroupName() {
        long version = ++nameVersion;
        groups.findGroup(group.conversationId()).thenAcceptAsync(result -> {
            if (closed || version != nameVersion || result.isEmpty()) return;
            var latest = result.get();
            // Preserve a name the user is still editing while metadata is refreshed.
            if (group.groupName().equals(groupNameField.getText())) groupNameField.setText(latest.groupName());
            group = latest;
        }, Platform::runLater);
    }

    private void loadMembers() {
        long version = ++membersVersion;
        groups.listMembers(group.conversationId()).whenCompleteAsync((result, failure) -> {
            if (closed || version != membersVersion) return;
            if (failure != null) {
                if (GroupService.membershipDenied(failure)) loseMembership();
                else statusLabel.setText(AuthFailure.message(failure));
                return;
            }
            long userId = currentUserId();
            var current = result.stream().filter(candidate -> candidate.userId() == userId).findFirst();
            if (current.isEmpty()) {
                loseMembership();
                return;
            }
            setPermissions(true, "ADMIN".equals(current.get().role()));
            membersTable.setItems(FXCollections.observableArrayList(result));
            statusLabel.setText(result.size() + " thành viên.");
        }, Platform::runLater);
    }

    private long currentUserId() {
        return session.current().map(result -> result.userId()).orElse(-1L);
    }

    private void loseMembership() {
        setPermissions(false, false);
        membersTable.getItems().clear();
        newMemberField.clear();
        statusLabel.setText("Bạn không còn là thành viên của nhóm này.");
    }

    private void setPermissions(boolean member, boolean admin) {
        this.member = member;
        groupNameField.setDisable(!admin);
        newMemberField.setDisable(!admin);
        addButton.setDisable(!admin);
        promoteButton.setDisable(!admin);
        removeButton.setDisable(!admin);
        saveButton.setDisable(!admin);
        leaveButton.setDisable(!member);
    }

    @Override
    public void close() throws Exception {
        closed = true;
        if (groupChanges != null) groupChanges.close();
    }
}
