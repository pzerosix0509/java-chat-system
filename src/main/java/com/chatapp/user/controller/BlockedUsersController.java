package com.chatapp.user.controller;

import com.chatapp.user.UserApp;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.component.UserDialogs;
import com.chatapp.user.service.BlockService;
import com.chatapp.user.session.UserSession;
import java.util.concurrent.CompletionException;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.fxml.FXML;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;

/** Lists only accounts blocked by the current user and supports unblocking them. */
public final class BlockedUsersController {
    @FXML private TableView<BlockService.BlockedUser> usersTable;
    @FXML private TableColumn<BlockService.BlockedUser, String> usernameColumn;
    @FXML private TableColumn<BlockService.BlockedUser, String> fullNameColumn;
    @FXML private Button unblockButton;
    @FXML private Button refreshButton;
    @FXML private Label statusLabel;

    private final UserSession session = UserSession.instance();
    private BlockService blocks;

    @FXML
    private void initialize() {
        usernameColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper("@" + cell.getValue().username()));
        fullNameColumn.setCellValueFactory(cell ->
                new ReadOnlyStringWrapper(cell.getValue().fullName()));
        unblockButton.setDisable(true);
        usersTable.getSelectionModel().selectedItemProperty().addListener((observable, oldValue, newValue) ->
                unblockButton.setDisable(newValue == null));
    }

    public void onShow() {
        var transport = session.transport();
        if (transport == null) {
            blocks = null;
            statusLabel.setText("Phiên đăng nhập không còn hiệu lực.");
            return;
        }
        blocks = UserApp.instance() == null
                ? new BlockService(transport)
                : UserApp.instance().blockService();
        loadUsers();
    }

    @FXML
    private void handleRefresh() {
        loadUsers();
    }

    @FXML
    private void handleUnblock() {
        var selected = usersTable.getSelectionModel().getSelectedItem();
        if (selected == null || blocks == null) return;

        Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
        confirmation.setTitle("Gỡ block người dùng");
        confirmation.setHeaderText("Gỡ block @" + selected.username() + "?");
        confirmation.setContentText("Người dùng này sẽ có thể xuất hiện lại khi tìm kiếm.");
        UserDialogs.style(confirmation);
        confirmation.showAndWait().filter(ButtonType.OK::equals).ifPresent(button -> {
            unblockButton.setDisable(true);
            statusLabel.setText("Đang gỡ block…");
            blocks.unblockUser(selected.userId()).whenCompleteAsync((ignored, failure) -> {
                if (failure != null) {
                    unblockButton.setDisable(false);
                    statusLabel.setText(AuthFailure.message(failure));
                    return;
                }
                loadUsers();
            }, Platform::runLater);
        });
    }

    private void loadUsers() {
        if (blocks == null) {
            onShow();
            if (blocks == null) return;
        }
        refreshButton.setDisable(true);
        unblockButton.setDisable(true);
        statusLabel.setText("Đang tải…");
        blocks.listBlockedUsers().whenCompleteAsync((users, failure) -> {
            refreshButton.setDisable(false);
            if (failure != null) {
                statusLabel.setText(AuthFailure.message(unwrap(failure)));
                return;
            }
            usersTable.setItems(FXCollections.observableArrayList(users));
            statusLabel.setText(users.isEmpty() ? "Bạn chưa block ai." : "");
        }, Platform::runLater);
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }
}
