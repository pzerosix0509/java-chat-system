package com.chatapp.admin;

import com.chatapp.admin.navigation.AdminNavigator;
import com.chatapp.common.config.AppConfig;
import com.chatapp.common.config.ConfigLoader;

import javafx.application.Application;
import javafx.scene.text.Font;
import javafx.stage.Stage;

public class AdminApp extends Application {
    private AppConfig config;

    @Override
    public void init() {
        config = ConfigLoader.load();
    }

    public AppConfig getAppConfig() {
        return config;
    }

    @Override
    public void start(Stage stage) throws Exception {
        loadBundledFonts();
        AdminNavigator.showLogin(stage);
        stage.show();
        if (getParameters() != null && getParameters().getRaw().contains("--smoke")) {
            if (!stage.isShowing() || stage.getScene().lookup("#usernameField") == null)
                throw new IllegalStateException("Missing login screen");
            System.out.println(getClass().getSimpleName() + " login ready");
            javafx.application.Platform.exit();
        }
    }

    private void loadBundledFonts() {
        Font.loadFont(
            AdminApp.class.getResourceAsStream(
                "/fonts/Inter-Variable.ttf"
            ),
            13
        );
    }

    public static void main(String[] args) {
        launch(args);
    }
}
