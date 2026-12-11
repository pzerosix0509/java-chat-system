package com.chatapp.user.component;

import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;

/** Applies the user workspace theme to a dialog's own scene. */
public final class UserDialogs {
    private UserDialogs() { }

    public static void style(Dialog<?> dialog) {
        var pane = dialog.getDialogPane();
        pane.getStylesheets().addAll(
                UserDialogs.class.getResource("/css/common.css").toExternalForm(),
                UserDialogs.class.getResource("/css/portal.css").toExternalForm());
        pane.getStyleClass().add("portal-dialog");
    }

    public static void styleDanger(Alert confirmation) {
        style(confirmation);
        confirmation.getDialogPane().lookupButton(ButtonType.OK).getStyleClass().add("portal-danger");
    }
}
