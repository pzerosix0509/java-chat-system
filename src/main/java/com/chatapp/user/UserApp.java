package com.chatapp.user;

import com.chatapp.user.session.UserSession;
import com.chatapp.user.navigation.UserNavigator;
import com.chatapp.user.service.BlockService;
import com.chatapp.common.config.AppConfig;
import com.chatapp.common.config.ConfigLoader;

import javafx.application.Application;
import javafx.scene.text.Font;
import javafx.stage.Stage;

public class UserApp extends Application {
    private static UserApp instance;
    private AppConfig config;
    private BlockService blockService;

    @Override
    public void init() {
        instance = this;
        config = ConfigLoader.load();
        blockService = new BlockService(UserSession.instance());
    }

    public static UserApp instance() {
        return instance;
    }

    public BlockService blockService() {
        if (blockService == null) blockService = new BlockService(UserSession.instance());
        return blockService;
    }

    public AppConfig getAppConfig() {
        return config;
    }

    @Override public void stop() {
        UserSession.instance().attach(null);
        blockService = null;
        instance = null;
    }

    @Override
    public void start(Stage stage) throws Exception {
        loadBundledFonts();
        UserNavigator.show(stage, UserNavigator.LOGIN_ROUTE);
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
            UserApp.class.getResourceAsStream(
                "/fonts/Inter-Variable.ttf"
            ),
            13
        );
    }

    public static void main(String[] args) {
        launch(args);
    }
}
