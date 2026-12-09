package com.chatapp.user.controller;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.service.ReportSpamService;
import com.chatapp.user.session.UserSession;
import java.util.List;
import java.util.concurrent.CompletionException;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;

/** Submits a spam/abuse report for another user. */
public final class SpamReportController {
    @FXML private TextField reportedUsernameField;
    @FXML private ComboBox<String> reportedUsernameComboBox;
    @FXML private ComboBox<String> reasonComboBox;
    @FXML private TextArea detailsArea;
    @FXML private Label statusLabel;
    @FXML private Button submitButton;
    @FXML private Button cancelButton;

    private final UserSession session = UserSession.instance();
    private ReportSpamService reports;
    private boolean submitting;
    private boolean modal;
    private boolean choosingMember;

    @FXML
    private void initialize() {
        reasonComboBox.getItems().setAll(
                "SPAM - Tin nhắn rác",
                "ABUSE - Ngôn từ xúc phạm",
                "SCAM - Lừa đảo",
                "OTHER - Khác");
        reasonComboBox.getSelectionModel().selectFirst();
    }

    public void onShow() {
        var transport = session.transport();
        reports = transport == null ? null : new ReportSpamService(session);
        if (transport == null) statusLabel.setText("Phiên đăng nhập không còn hiệu lực.");
    }

    void onShowForUser(String username) {
        modal = true;
        reportedUsernameField.setText(username);
        reportedUsernameField.setDisable(true);
        cancelButton.setCancelButton(true);
        onShow();
    }

    void onShowForGroup(List<String> usernames) {
        modal = true;
        choosingMember = true;
        reportedUsernameField.setVisible(false);
        reportedUsernameField.setManaged(false);
        reportedUsernameComboBox.setVisible(true);
        reportedUsernameComboBox.setManaged(true);
        setUsers(usernames);
        cancelButton.setCancelButton(true);
        onShow();
    }

    void setUsers(List<String> usernames) {
        if (!choosingMember) return;
        String selected = reportedUsernameComboBox.getValue();
        reportedUsernameComboBox.getItems().setAll(usernames);
        if (selected != null && usernames.contains(selected)) reportedUsernameComboBox.setValue(selected);
        else reportedUsernameComboBox.setValue(null);
    }

    @FXML
    private void handleSubmit() {
        if (submitting) return;
        String username = choosingMember ? reportedUsernameComboBox.getValue() : reportedUsernameField.getText();
        String reason = reasonComboBox.getValue() == null ? "SPAM" : reasonComboBox.getValue();
        String details = detailsArea.getText() == null ? "" : detailsArea.getText().strip();
        if (username == null || username.isBlank()
                || (choosingMember && !reportedUsernameComboBox.getItems().contains(username))) {
            statusLabel.setText(choosingMember ? "Chọn thành viên cần báo cáo." : "Vui lòng nhập tên đăng nhập người bị báo cáo.");
            return;
        }
        username = username.strip();
        var current = session.current().orElse(null);
        if (current != null && current.username() != null && current.username().equalsIgnoreCase(username)) {
            statusLabel.setText("Bạn không thể tự báo cáo chính mình.");
            return;
        }
        if (reports == null) onShow();
        if (reports == null) return;

        submitting = true;
        setBusy(true);
        statusLabel.setText("Đang gửi báo cáo...");
        reports.reportUser(username, reason, details).whenCompleteAsync((reportId, failure) -> {
            submitting = false;
            setBusy(false);
            if (failure != null) {
                statusLabel.setText(AuthFailure.message(unwrap(failure)));
                return;
            }
            statusLabel.setText("Đã gửi báo cáo #" + reportId + ". Cảm ơn bạn.");
            if (modal) {
                submitButton.setDisable(true);
                cancelButton.setText("Đóng");
                return;
            }
            reportedUsernameField.clear();
            detailsArea.clear();
            reasonComboBox.getSelectionModel().selectFirst();
        }, Platform::runLater);
    }

    @FXML
    private void handleCancel() {
        if (modal) {
            cancelButton.getScene().getWindow().hide();
            return;
        }
        reportedUsernameField.clear();
        detailsArea.clear();
        reasonComboBox.getSelectionModel().selectFirst();
        statusLabel.setText("");
    }

    private void setBusy(boolean busy) {
        submitButton.setDisable(busy);
        cancelButton.setDisable(busy);
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        return cause;
    }
}
