package com.chatapp.user.session;

import com.chatapp.common.network.HeartbeatTask;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import com.chatapp.user.auth.AuthResult;

/** UI-side session. Listeners are explicit so logout can detach them. */
public final class UserSession {

    private static final UserSession INSTANCE = new UserSession();

    private final List<Consumer<Optional<AuthResult>>> listeners = new CopyOnWriteArrayList<>();
    private volatile AuthResult current;
    private volatile HeartbeatTask transport;
    private String loginNotice;

    public HeartbeatTask transport() { return transport; }

    public void attach(HeartbeatTask next) {
        if (transport != null) transport.close();
        transport = next;
    }

    public static UserSession instance() {
        return INSTANCE;
    }

    public void set(AuthResult result) {
        current = result;
        publish();
    }

    public Optional<AuthResult> current() {
        return Optional.ofNullable(current);
    }

    public void clear() {
        clearWithLoginNotice(null);
    }

    public void clearWithLoginNotice(String notice) {
        attach(null);
        current = null;
        loginNotice = notice;
        publish();
    }

    public Optional<String> takeLoginNotice() {
        var notice = Optional.ofNullable(loginNotice);
        loginNotice = null;
        return notice;
    }

    public void addListener(Consumer<Optional<AuthResult>> listener) {
        listeners.add(listener);
    }

    public boolean removeListener(Consumer<Optional<AuthResult>> listener) {
        return listeners.remove(listener);
    }

    public int listenerCount() {
        return listeners.size();
    }

    private void publish() {
        Optional<AuthResult> snapshot = Optional.ofNullable(current);
        listeners.forEach(listener -> listener.accept(snapshot));
    }
}
