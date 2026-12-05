package com.chatapp.user.controller;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.service.GroupService;
import com.chatapp.user.session.UserSession;
import java.util.concurrent.CompletionException;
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
public final class GroupSettingsController {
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

    @FXML
    private void initialize() {
        usernameColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper("@" + cell.getValue().username()));
        fullNameColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().fullName()));
        roleColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().role()));
        statusColumn.setCellValueFactory(cell -> new ReadOnlyStringWrapper(cell.getValue().online() ? "Online" : "Offline"));
    }

    public void setGroup(GroupService.Group group) { this.group = group; if (groupNameField != null) renderGroup(); }

    public void onShow() {
        var transport = session.transport();
        if (transport == null) { statusLabel.setText("Phiên đăng nhập không còn hiệu lực."); return; }
        groups = new GroupService(transport);
        if (group == null) { statusLabel.setText("Chưa chọn nhóm."); return; }
        renderGroup(); loadMembers();
    }

    @FXML private void handleAdd() {
        if (group == null || newMemberField.getText() == null || newMemberField.getText().strip().isEmpty()) { statusLabel.setText("Nhập username thành viên."); return; }
        groups.addMember(group.conversationId(), newMemberField.getText().strip()).whenCompleteAsync((ignored, failure) -> {
            if (failure != null) statusLabel.setText(AuthFailure.message(unwrap(failure))); else { newMemberField.clear(); loadMembers(); }
        }, Platform::runLater);
    }
    @FXML private void handlePromote() { changeSelected(true); }
    @FXML private void handleRemove() { changeSelected(false); }
    @FXML private void handleSave() {
        if (group == null) return;
        groups.rename(group.conversationId(), groupNameField.getText()).whenCompleteAsync((ignored, failure) -> {
            statusLabel.setText(failure == null ? "Đã lưu tên nhóm." : AuthFailure.message(unwrap(failure)));
        }, Platform::runLater);
    }
    @FXML private void handleLeave() {
        if (group == null) return;
        groups.leave(group.conversationId()).whenCompleteAsync((ignored, failure) -> statusLabel.setText(
                failure == null ? "Đã rời nhóm." : AuthFailure.message(unwrap(failure))), Platform::runLater);
    }

    private void changeSelected(boolean promote) {
        var selected = membersTable.getSelectionModel().getSelectedItem();
        if (group == null || selected == null) { statusLabel.setText("Chọn một thành viên trước."); return; }
        var request = promote ? groups.promoteMember(group.conversationId(), selected.userId()) : groups.removeMember(group.conversationId(), selected.userId());
        request.whenCompleteAsync((ignored, failure) -> { if (failure != null) statusLabel.setText(AuthFailure.message(unwrap(failure))); else loadMembers(); }, Platform::runLater);
    }

    private void renderGroup() { groupNameField.setText(group.groupName()); encryptedGroupCheckBox.setSelected(group.encrypted()); encryptedGroupCheckBox.setDisable(true); }
    private void loadMembers() { groups.listMembers(group.conversationId()).whenCompleteAsync((result, failure) -> { if (failure != null) statusLabel.setText(AuthFailure.message(unwrap(failure))); else { membersTable.setItems(FXCollections.observableArrayList(result)); statusLabel.setText(result.size() + " thành viên."); } }, Platform::runLater); }
    private static Throwable unwrap(Throwable failure) { Throwable cause = failure; while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause(); return cause; }
}
