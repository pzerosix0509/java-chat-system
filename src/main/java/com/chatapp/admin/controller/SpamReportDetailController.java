package com.chatapp.admin.controller;

import com.chatapp.admin.dto.SpamReportRow;
import com.chatapp.admin.dto.UserRow;
import com.chatapp.admin.service.SpamReportService;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.VBox;

public final class SpamReportDetailController {
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm");

    @FXML private Label reportCodeLabel, reportReasonLabel, reportTimeLabel, reportStatusLabel;
    @FXML private Label reporterAvatarLabel, reporterNameLabel, reporterUsernameLabel;
    @FXML private Label accusedAvatarLabel, accusedNameLabel, accusedUsernameLabel, accusedStatusLabel;
    @FXML private Label reportContentLabel, contextTimeLabel, contextTypeLabel, messageReferenceLabel;
    @FXML private Label validationLabel, reviewSummaryLabel;
    @FXML private VBox reviewForm;
    @FXML private ComboBox<String> durationComboBox;
    @FXML private TextArea adminReasonArea;
    @FXML private Button lockAccountButton, noLockButton, refreshButton;

    private SpamReportService service;
    private SpamReportRow report;
    private long reportId;
    private int generation;
    private Runnable back = () -> {};
    private Consumer<String> toast = message -> {};

    @FXML private void initialize() {
        durationComboBox.getItems().setAll("24 giờ", "3 ngày", "7 ngày", "30 ngày", "Vĩnh viễn");
        durationComboBox.getSelectionModel().selectFirst();
        showForm(false);
    }

    public void load(SpamReportService service, long reportId) {
        this.service = service;
        this.reportId = reportId;
        refreshReport();
    }

    public void setBackHandler(Runnable handler) { back = handler; }
    public void setToastHandler(Consumer<String> handler) { toast = handler; }

    @FXML private void goBack() {
        generation++;
        back.run();
    }

    @FXML private void refreshReport() {
        if (service == null) return;
        int version = ++generation;
        refreshButton.setDisable(true);
        showForm(false);
        notice("Đang tải báo cáo…");
        service.detail(reportId).whenCompleteAsync((result, error) -> {
            if (version != generation) return;
            refreshButton.setDisable(false);
            if (error != null) {
                report = null;
                notice(SpamReportService.errorMessage(error));
                return;
            }
            render(result);
        }, Platform::runLater);
    }

    @FXML private void lockAccount() {
        String reason = adminReasonArea.getText().strip();
        if (reason.isBlank() || reason.length() > 500) {
            notice("Nhập lý do khóa từ 1 đến 500 ký tự.");
            return;
        }
        int index = durationComboBox.getSelectionModel().getSelectedIndex();
        if (index < 0) {
            notice("Chọn thời hạn khóa.");
            return;
        }
        submit(switch (index) {
            case 0 -> "24_HOURS";
            case 1 -> "3_DAYS";
            case 2 -> "7_DAYS";
            case 3 -> "30_DAYS";
            default -> "PERMANENT";
        }, reason);
    }

    @FXML private void doNotLock() { submit(null, ""); }

    private void submit(String duration, String reason) {
        if (report == null || !report.status().pending()) return;
        int version = ++generation;
        lockAccountButton.setDisable(true);
        noLockButton.setDisable(true);
        refreshButton.setDisable(true);
        notice("Đang lưu quyết định…");
        service.review(reportId, duration, reason).whenCompleteAsync((result, error) -> {
            if (version != generation) return;
            refreshButton.setDisable(false);
            if (error != null) {
                notice(SpamReportService.errorMessage(error) + " Bấm Làm mới trước khi thử lại.");
                return;
            }
            render(result);
            toast.accept(result.status() == SpamReportRow.Status.ACTIONED
                ? "Đã xử lý báo cáo và khóa tài khoản." : "Đã xử lý báo cáo mà không áp dụng khóa.");
        }, Platform::runLater);
    }

    private void render(SpamReportRow row) {
        report = row;
        var detail = row.detail();
        reportCodeLabel.setText("SP-" + row.id());
        reportReasonLabel.setText(row.reason());
        reportTimeLabel.setText(row.createdAt().format(DATE_TIME));
        reportStatusLabel.setText(row.status().getLabel());
        reportStatusLabel.getStyleClass().setAll("spam-status-badge", row.status().style());
        reporterAvatarLabel.setText(row.reporter().getInitials());
        reporterNameLabel.setText(row.reporter().fullName());
        reporterUsernameLabel.setText("@" + row.reporter().username());
        accusedAvatarLabel.setText(row.accused().getInitials());
        accusedNameLabel.setText(row.accused().fullName());
        accusedUsernameLabel.setText("@" + row.accused().username());
        String accountStatus = UserRow.Status.valueOf(detail.accountStatus()).getLabel();
        if (detail.lockedUntil() != null) accountStatus += " · Đến " + detail.lockedUntil().format(DATE_TIME);
        accusedStatusLabel.setText(accountStatus);
        reportContentLabel.setText(detail.description().isBlank() ? "Không có mô tả bổ sung." : detail.description());
        contextTimeLabel.setText(detail.messageTime() == null ? "—" : detail.messageTime().format(DATE_TIME));
        contextTypeLabel.setText(switch (detail.conversationType()) {
            case "DIRECT" -> "Hội thoại trực tiếp";
            case "GROUP" -> "Nhóm chat";
            default -> "—";
        });
        String reference = detail.messageId() == null ? "Không có tin nhắn liên kết." : "Tin nhắn #" + detail.messageId();
        if (detail.deleted()) reference += " · Đã xóa";
        if (detail.encrypted()) reference += " · Đã mã hóa";
        messageReferenceLabel.setText(reference);
        reviewSummaryLabel.setText(detail.reviewedAt() == null ? "" :
            "Đã ghi nhận bởi " + (detail.reviewer().isBlank() ? "quản trị viên" : "@" + detail.reviewer())
                + " · " + detail.reviewedAt().format(DATE_TIME));
        showForm(row.status().pending());
        // The server applies the same target/status restrictions as ADMIN-01.
        lockAccountButton.setDisable(!"ACTIVE".equals(detail.accountStatus()));
        noLockButton.setDisable(false);
        notice("");
    }

    private void showForm(boolean visible) {
        reviewForm.setVisible(visible);
        reviewForm.setManaged(visible);
    }

    private void notice(String text) {
        validationLabel.setText(text);
        validationLabel.setVisible(!text.isBlank());
        validationLabel.setManaged(!text.isBlank());
    }
}
