package com.chatapp.user.controller;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.navigation.UserRoute;
import com.chatapp.user.service.GroupService;
import com.chatapp.user.session.UserSession;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;

/** Creates a group with the current user as its first administrator. */
public final class CreateGroupController {
    @FXML private javafx.scene.control.CheckBox encryptedBox;
    @FXML private TextField groupNameField;
    @FXML private TextField memberUsernameField;
    @FXML private ListView<String> selectedMembersList;
    @FXML private Button addMemberButton;
    @FXML private Button createButton;
    @FXML private Button cancelButton;
    @FXML private Label statusLabel;

    private final UserSession session = UserSession.instance();
    private final ObservableList<String> selectedMembers = FXCollections.observableArrayList();
    private GroupService groups;
    private Consumer<UserRoute> navigation = route -> { };

    @FXML
    private void initialize() { selectedMembersList.setItems(selectedMembers); }

    public void setNavigation(Consumer<UserRoute> navigation) { this.navigation = navigation == null ? route -> { } : navigation; }

    public void setInitialMember(String username) {
        if (username != null && !username.isBlank() && !selectedMembers.contains(username.strip())) selectedMembers.add(username.strip());
    }

    public void onShow() {
        var transport = session.transport();
        if (transport == null) { groups = null; statusLabel.setText("Phiên đăng nhập không còn hiệu lực."); return; }
        groups = new GroupService(transport);
    }

    @FXML private void handleAddMember() {
        String username = memberUsernameField.getText() == null ? "" : memberUsernameField.getText().strip();
        if (username.isEmpty()) { statusLabel.setText("Nhập tên đăng nhập thành viên."); return; }
        if (selectedMembers.stream().anyMatch(value -> value.equalsIgnoreCase(username))) { statusLabel.setText("Thành viên đã được chọn."); return; }
        selectedMembers.add(username); memberUsernameField.clear(); statusLabel.setText("");
    }

    @FXML private void handleCreate() {
        String name = groupNameField.getText() == null ? "" : groupNameField.getText().strip();
        if (name.isEmpty()) { statusLabel.setText("Nhập tên nhóm."); return; }
        if (selectedMembers.isEmpty()) { statusLabel.setText("Chọn ít nhất một thành viên khác."); return; }
        if (groups == null) onShow();
        if (groups == null) return;
        setBusy(true); statusLabel.setText("Đang tạo nhóm…");
        boolean encrypted=encryptedBox.isSelected();
        var ready=encrypted?com.chatapp.user.chat.CryptoUi.unlock():java.util.concurrent.CompletableFuture.completedFuture(session.crypto());
        ready.thenCompose(crypto -> groups.createGroup(name, new ArrayList<>(selectedMembers),encrypted)
            .thenCompose(id -> encrypted?crypto.prepare(id).thenApply(version -> id):java.util.concurrent.CompletableFuture.completedFuture(id))).whenCompleteAsync((id, failure) -> {
            setBusy(false);
            if (failure != null) { statusLabel.setText(AuthFailure.message(unwrap(failure))); return; }
            statusLabel.setText("Đã tạo nhóm #" + id + "."); selectedMembers.clear(); groupNameField.clear();
        }, Platform::runLater);
    }

    @FXML private void handleCancel() { navigation.accept(UserRoute.GROUPS); }

    private void setBusy(boolean busy) { addMemberButton.setDisable(busy); createButton.setDisable(busy); cancelButton.setDisable(busy); }
    private static Throwable unwrap(Throwable failure) { Throwable cause = failure; while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause(); return cause; }
}
