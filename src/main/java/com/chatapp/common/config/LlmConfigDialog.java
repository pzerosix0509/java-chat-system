package com.chatapp.common.config;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;
import javafx.application.Application;
import javafx.geometry.Insets;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.stage.Stage;

/** Server-host-only editor for the external LLM settings. */
public final class LlmConfigDialog extends Application {
    @Override public void start(Stage unused) {
        String path = System.getProperty("app.config", System.getenv("CHATAPP_CONFIG"));
        if (path == null || path.isBlank()) {
            new Alert(Alert.AlertType.ERROR, "Hãy chỉ định file cấu hình máy chủ bằng app.config hoặc CHATAPP_CONFIG.").showAndWait();
            return;
        }
        try {
            var file = new LlmSettingsFile(Path.of(path));
            var environment = ConfigLoader.serverEnvironment(Path.of(""), System.getenv());
            createDialog(file, file.read(), ConfigLoader.llmKeyFromEnvironment(environment),
                    environment.get("OPENAI_API_URL")).showAndWait();
        } catch (IOException | IllegalArgumentException failure) {
            new Alert(Alert.AlertType.ERROR, "Không thể đọc file cấu hình máy chủ.").showAndWait();
        }
    }

    static Dialog<ButtonType> createDialog(
            LlmSettingsFile file, Properties settings, String environmentKey, String environmentEndpoint) {
        var dialog = new Dialog<ButtonType>();
        dialog.setTitle("Cấu hình LLM");
        dialog.setHeaderText("API tương thích OpenAI");
        var save = new ButtonType("Lưu", ButtonBar.ButtonData.OK_DONE);
        var pane = dialog.getDialogPane();
        pane.getButtonTypes().addAll(save, ButtonType.CANCEL);

        var enabled = new CheckBox("Bật trợ lý LLM");
        enabled.setId("llmEnabled");
        enabled.setSelected(Boolean.parseBoolean(settings.getProperty("llm.enabled")));
        var provider = field(settings, "llm.provider", "openai");
        var endpoint = field(settings, "llm.api.base.url", "https://api.openai.com/v1");
        if (environmentEndpoint != null) {
            endpoint.setText(environmentEndpoint);
            endpoint.setEditable(false);
            endpoint.setTooltip(new Tooltip("Đang dùng OPENAI_API_URL"));
        }
        var model = field(settings, "llm.model", "gpt-5.4-mini");
        var timeout = field(settings, "llm.timeout.seconds", "15");
        var key = new PasswordField();
        key.setId("llmApiKey");
        key.setPromptText(environmentKey == null ? "Để trống để giữ key đã lưu" : "Đang dùng key từ .env hoặc môi trường");
        var remove = new CheckBox("Xóa API key đã lưu trong file");
        if (environmentKey == null) key.disableProperty().bind(remove.selectedProperty());
        else key.setDisable(true);
        var status = new Label("Máy chủ sẽ dùng cấu hình sau khi khởi động lại.");
        status.setWrapText(true);

        var form = new GridPane();
        form.setPadding(new Insets(12));
        form.setHgap(12);
        form.setVgap(10);
        form.setPrefWidth(560);
        form.add(enabled, 0, 0, 2, 1);
        form.addRow(1, new Label("Nhà cung cấp"), provider);
        form.addRow(2, new Label("URL gốc"), endpoint);
        form.addRow(3, new Label("Model"), model);
        form.addRow(4, new Label("Timeout (giây)"), timeout);
        form.addRow(5, new Label("API key"), key);
        form.add(remove, 1, 6);
        form.add(status, 0, 7, 2, 1);
        GridPane.setHgrow(endpoint, Priority.ALWAYS);
        pane.setContent(form);

        pane.lookupButton(save).addEventFilter(javafx.event.ActionEvent.ACTION, event -> {
            try {
                file.save(enabled.isSelected(), provider.getText(), endpoint.getText(), model.getText(), timeout.getText(),
                        remove.isSelected() ? "" : key.getText(), remove.isSelected(), environmentKey);
            } catch (ConfigurationException invalid) {
                status.setText(invalid.getMessage());
                event.consume();
            } catch (IOException failure) {
                status.setText("Không thể lưu file cấu hình máy chủ.");
                event.consume();
            }
        });
        dialog.setOnHidden(event -> key.clear());
        return dialog;
    }

    private static TextField field(Properties settings, String property, String fallback) {
        String value = settings.getProperty(property, "");
        return new TextField(value.isBlank() ? fallback : value);
    }
}
