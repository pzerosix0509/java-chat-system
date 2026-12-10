package com.chatapp.common.config;

import com.chatapp.common.util.DbUtil;
import java.sql.SQLException;
import java.util.Arrays;

/** CLI diagnostics; --connect-db performs a read-only SELECT 1 against the configured DB. */
public final class ConfigCheck {
    private ConfigCheck() {
    }

    public static void main(String[] args) {
        if (Arrays.stream(args).anyMatch(arg -> !arg.equals("--server") && !arg.equals("--connect-db"))) {
            throw new ConfigurationException("Usage: ConfigCheck [--server] [--connect-db]");
        }
        boolean connect = Arrays.asList(args).contains("--connect-db");
        boolean server = connect || Arrays.asList(args).contains("--server");
        AppConfig config = server ? ConfigLoader.loadServer() : ConfigLoader.load();
        if (server) {
            config.validateServer();
        }
        if (connect) {
            checkDatabase(config.database());
        }
        System.out.println("Configuration OK: server=" + config.server().host() + ":" + config.server().port());
        if (connect) {
            System.out.println("PostgreSQL connection OK: SELECT 1");
        }
    }

    private static void checkDatabase(DatabaseConfig database) {
        try (var factory = new DbUtil(database);
             var connection = factory.getConnection();
             var statement = connection.createStatement()) {
            statement.setQueryTimeout(5);
            try (var result = statement.executeQuery("SELECT 1")) {
                if (!result.next() || result.getInt(1) != 1) {
                    throw new ConfigurationException("PostgreSQL connectivity check returned an unexpected result");
                }
            }
        } catch (SQLException exception) {
            // Driver messages can contain usernames/URLs; retain only the SQLSTATE.
            throw new ConfigurationException(
                "PostgreSQL connection failed; check db.url/db.username/db.password (SQLSTATE "
                    + exception.getSQLState() + ")"
            );
        }
    }

}
