package com.chatapp.launch;

import com.chatapp.user.UserApp;

/** Keep Main-Class separate from Application for JavaFX on the class path. */
public final class UserLauncher {
    public static void main(String[] args) {
        UserApp.main(args);
    }
}
