package com.chatapp.server;

import com.chatapp.common.util.DbUtil;
import org.postgresql.PGConnection;
import org.slf4j.LoggerFactory;
import java.sql.SQLException;
import java.util.function.LongConsumer;

/** PostgreSQL delivers NOTIFY only after the transaction changing the account commits. */
final class AccountStatusListener implements AutoCloseable {
    private final Thread reader;
    private volatile boolean closed;

    AccountStatusListener(DbUtil database, LongConsumer disabled) {
        reader = Thread.ofVirtual().name("account-status-listener").start(() -> {
            while (!closed) {
                try (var conn = database.openNotificationConnection(); var listen = conn.createStatement()) {
                    listen.execute("LISTEN account_disabled");
                    var postgres = conn.unwrap(PGConnection.class);
                    while (!closed) {
                        var changes = postgres.getNotifications(1000);
                        if (changes != null) for (var change : changes) {
                            try { disabled.accept(Long.parseLong(change.getParameter())); }
                            catch (NumberFormatException ignored) { /* Ignore unknown payloads. */ }
                        }
                    }
                } catch (SQLException failure) {
                    if (closed) return;
                    LoggerFactory.getLogger(AccountStatusListener.class).warn("Account listener disconnected ({})", failure.getSQLState());
                    try { Thread.sleep(1000); }
                    catch (InterruptedException stop) { return; }
                }
            }
        });
    }

    @Override public void close() {
        closed = true;
        reader.interrupt();
        try { reader.join(5000); }
        catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
    }
}
