package com.chatapp.user.controller;

import com.chatapp.user.auth.AuthFailure;
import com.chatapp.user.service.LlmAssistService;
import com.chatapp.user.session.UserSession;
import java.util.concurrent.CompletionException;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;

/** Calls server-side LLM assist and lets the user apply/copy the result manually. */
public final class LlmAssistController {
    @FXML private TextArea inputArea;
    @FXML private TextArea outputArea;
    @FXML private Label statusLabel;
    @FXML private Button rewriteButton;
    @FXML private Button suggestButton;
    @FXML private Button clearButton;
    @FXML private Button useButton;
    @FXML private Button copyButton;

    private final UserSession session = UserSession.instance();
    private LlmAssistService llm;
    private boolean busy;

    public void onShow() {
        var transport = session.transport();
        llm = transport == null ? null : new LlmAssistService(session);
        if (transport == null) statusLabel.setText("Phiên đăng nhập không còn hiệu lực.");
    }

    @FXML private void handleRewrite() { run(LlmAssistService.Mode.REWRITE); }
    @FXML private void handleSuggest() { run(LlmAssistService.Mode.SUGGEST_REPLY); }

    @FXML
    private void handleClear() {
        inputArea.clear();
        outputArea.clear();
        statusLabel.setText("");
    }

    @FXML
    private void handleUseResult() {
        String text = outputArea.getText() == null ? "" : outputArea.getText().strip();
        if (text.isEmpty()) { statusLabel.setText("Chưa có kết quả để dùng."); return; }
        copyToClipboard(text);
        statusLabel.setText("Đã sao chép kết quả. Dán vào ô soạn chat để chỉnh sửa và gửi khi bạn sẵn sàng.");
    }

    @FXML
    private void handleCopy() {
        String text = outputArea.getText() == null ? "" : outputArea.getText().strip();
        if (text.isEmpty()) { statusLabel.setText("Chưa có kết quả để sao chép."); return; }
        copyToClipboard(text);
        statusLabel.setText("Đã sao chép kết quả.");
    }

    private void run(LlmAssistService.Mode mode) {
        if (busy) return;
        String input = inputArea.getText() == null ? "" : inputArea.getText().strip();
        if (input.isEmpty()) { statusLabel.setText("Vui lòng nhập nội dung cần hỗ trợ."); return; }
        if (llm == null) onShow();
        if (llm == null) return;
        busy = true;
        setBusy(true);
        statusLabel.setText(mode == LlmAssistService.Mode.REWRITE ? "Đang chỉnh sửa câu..." : "Đang tạo gợi ý trả lời...");
        var future = mode == LlmAssistService.Mode.REWRITE ? llm.rewrite(input) : llm.suggestReply(input);
        future.whenCompleteAsync((result, failure) -> {
            busy = false;
            setBusy(false);
            if (failure != null) {
                statusLabel.setText(AuthFailure.message(unwrap(failure)) + " (bấm lại để thử)");
                return;
            }
            outputArea.setText(result);
            statusLabel.setText("Đã có kết quả. Bạn có thể sao chép/dán vào ô chat và tự quyết định gửi.");
        }, Platform::runLater);
    }

    private void setBusy(boolean value) {
        rewriteButton.setDisable(value);
        suggestButton.setDisable(value);
        clearButton.setDisable(value);
    }

    private static void copyToClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        return cause;
    }
}
