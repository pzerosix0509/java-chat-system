package com.chatapp.common.util;

import static org.junit.jupiter.api.Assertions.*;

import com.chatapp.common.config.DatabaseConfig;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DbUtilIT {
    @Test void poolCommitsRollsBackAndResetsReturnedConnections() throws Exception {
        String url = System.getenv("CHATAPP_TEST_DB_URL");
        assertNotNull(url, "CHATAPP_TEST_DB_URL is required");
        assertTrue(url.matches("jdbc:postgresql://[^/]+/core01_test(\\?.*)?"));
        var settings = new DatabaseConfig(url,
            System.getenv("CHATAPP_TEST_DB_USERNAME"),
            System.getenv("CHATAPP_TEST_DB_PASSWORD"), "org.postgresql.Driver", 1);
        String table = "data01_" + UUID.randomUUID().toString().replace("-", "");
        try (var pool = new DbUtil(settings)) {
            try {
                pool.inTransaction(connection -> {
                    try (var statement = connection.createStatement()) {
                        statement.execute("CREATE TABLE " + table + " (id INTEGER PRIMARY KEY)");
                    }
                    return null;
                });
                pool.inTransaction(connection -> {
                    try (var insert = connection.prepareStatement("INSERT INTO " + table + " VALUES (?)")) {
                        insert.setInt(1, 1);
                        assertEquals(1, insert.executeUpdate());
                    }
                    return null;
                });
                assertThrows(SQLException.class, () -> pool.inTransaction(connection -> {
                    try (var insert = connection.prepareStatement("INSERT INTO " + table + " VALUES (?)")) {
                        insert.setInt(1, 2);
                        insert.executeUpdate();
                        insert.setInt(1, 1);
                        insert.executeUpdate();
                    }
                    return null;
                }));
                try (var connection = pool.getConnection();
                     var statement = connection.createStatement()) {
                    assertTrue(connection.getAutoCommit(), "Pool resets transaction state");
                    try (var rows = statement.executeQuery("SHOW TIME ZONE")) {
                        assertTrue(rows.next());
                        assertEquals("UTC", rows.getString(1));
                    }
                    try (var rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
                        assertTrue(rows.next());
                        assertEquals(1, rows.getInt(1), "The partial insert must be rolled back");
                    }
                }
            } finally {
                try (var connection = pool.getConnection(); var statement = connection.createStatement()) {
                    statement.execute("DROP TABLE IF EXISTS " + table);
                }
            }
        }
    }
}
