package com.chatapp.user.controller;

import com.chatapp.common.llm.LlmLimits;
import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.service.LlmAssistService;
import com.chatapp.user.service.LlmAssistService.Mode;
import com.chatapp.user.session.UserSession;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.TextArea;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;

/** Previews the exact text shared with the provider and applies results on demand. */
public final class LlmAssistController {
    @FXML private TextArea inputArea;
    @FXML private TextArea outputArea;
    @FXML private Label statusLabel;
    @FXML private Label lengthLabel;
    @FXML private CheckBox consent;
    @FXML private ProgressIndicator loading;
    @FXML private Button rewriteButton;
    @FXML private Button suggestButton;
    @FXML private Button retryButton;
    @FXML private Button draftButton;
    @FXML private Button selectionButton;
    @FXML private Button useButton;
    @FXML private Button copyButton;

    private final LlmAssistService llm = new LlmAssistService(UserSession.instance());
    private boolean encryptedGroup;
    private boolean closed;
    private Mode failedMode;
    private Supplier<String> draft;
    private Supplier<String> selection;
    private Consumer<String> apply;

    @FXML private void initialize() {
        useButton.setDisable(true);
        copyButton.setDisable(true);
        retryButton.setDisable(true);
        lengthLabel.setText("0 / " + LlmLimits.INPUT_LENGTH);
        inputArea.textProperty().addListener((property, previous, next) -> {
            consent.setSelected(false);
            lengthLabel.setText(next.strip().length() + " / " + LlmLimits.INPUT_LENGTH);
            clearOutput();
        });
    }

    public void onShow() {
        if (UserSession.instance().transport() == null) {
            statusLabel.setText("Phiên đăng nhập không còn hiệu lực.");
        }
    }

    void configure(boolean encryptedGroup, Supplier<String> draft, int selectedCount,
                   Supplier<String> selection, Consumer<String> apply) {
        this.encryptedGroup = encryptedGroup;
        this.draft = draft;
        this.selection = selection;
        this.apply = apply;
        show(draftButton, true);
        selectionButton.setText("Lấy tin đã chọn (" + selectedCount + ")");
        show(selectionButton, true);
        show(useButton, true);
        show(consent, encryptedGroup);
        onShow();
    }

    void close() {
        closed = true;
        inputArea.clear();
        clearOutput();
    }

    @FXML private void handleDraft() { load(draft); }
    @FXML private void handleSelection() { load(selection); }
    @FXML private void handleRewrite() { run(Mode.REWRITE); }
    @FXML private void handleSuggest() { run(Mode.SUGGEST_REPLY); }
    @FXML private void handleRetry() { if (failedMode != null) run(failedMode); }

    private void load(Supplier<String> source) {
        try {
            inputArea.setText(source.get());
            statusLabel.setText("");
        } catch (AuthFailure failure) {
            statusLabel.setText(failure.getMessage());
        }
    }

    @FXML private void handleUseResult() {
        if (apply != null && !outputArea.getText().isBlank()) apply.accept(outputArea.getText());
    }

    @FXML private void handleCopy() {
        var content = new ClipboardContent();
        content.putString(outputArea.getText());
        Clipboard.getSystemClipboard().setContent(content);
        statusLabel.setText("Đã sao chép kết quả.");
    }

    private void run(Mode mode) {
        clearOutput();
        setBusy(true);
        statusLabel.setText(mode == Mode.REWRITE ? "Đang chỉnh sửa câu…" : "Đang tạo gợi ý trả lời…");
        llm.assist(mode, inputArea.getText(), encryptedGroup, consent.isSelected())
                .whenCompleteAsync((result, failure) -> {
                    if (closed) return;
                    setBusy(false);
                    if (failure != null) {
                        failedMode = mode;
                        retryButton.setDisable(false);
                        statusLabel.setText(AuthFailure.message(failure));
                        return;
                    }
                    outputArea.setText(result);
                    useButton.setDisable(false);
                    copyButton.setDisable(false);
                    statusLabel.setText("");
                }, Platform::runLater);
    }

    private void clearOutput() {
        outputArea.clear();
        useButton.setDisable(true);
        copyButton.setDisable(true);
    }

    private void setBusy(boolean busy) {
        show(loading, busy);
        inputArea.setDisable(busy);
        consent.setDisable(busy);
        draftButton.setDisable(busy);
        selectionButton.setDisable(busy);
        rewriteButton.setDisable(busy);
        suggestButton.setDisable(busy);
        retryButton.setDisable(true);
    }

    private static void show(javafx.scene.Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }
}
