package com.chatapp.common.util;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;

/**
 * Chay thu de xac nhan: Java -> JDBC -> localhost:5432 -> PostgreSQL container.
 *
 * Day la smoke test, khong phai code DAO production. Bang test duoc tao rieng
 * de khong anh huong den schema cua ung dung.
 */
public final class DatabaseSmokeTest {
    private static final String URL =
            "jdbc:postgresql://localhost:5432/chat_app_db";
    private static final String USER = "postgres";
    private static final String PASSWORD = "postgres";

    private DatabaseSmokeTest() {
    }

    public static void main(String[] args) throws Exception {
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD)) {
            System.out.println("JDBC connection: OK");
            System.out.println("Database: " + connection.getCatalog());

            printServerInfo(connection);
            createTestTable(connection);
            insertTestRow(connection);
            printTestRows(connection);
        }
    }

    private static void printServerInfo(Connection connection) throws Exception {
        String sql = "SELECT current_database(), inet_server_port(), version(), current_setting('data_directory')";
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            if (resultSet.next()) {
                System.out.println("PostgreSQL database: " + resultSet.getString(1));
                System.out.println("PostgreSQL port: " + resultSet.getInt(2));
                System.out.println("PostgreSQL version: " + resultSet.getString(3));
                System.out.println("PostgreSQL data directory: " + resultSet.getString(4));
            }
        }
    }

    private static void createTestTable(Connection connection) throws Exception {
        String sql = """
                CREATE TABLE IF NOT EXISTS jdbc_smoke_test (
                    id BIGINT GENERATED ALWAYS AS IDENTITY,
                    marker VARCHAR(100) NOT NULL,
                    created_at TIMESTAMPTZ(6) NOT NULL,
                    PRIMARY KEY (id)
                )
                """;
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private static void insertTestRow(Connection connection) throws Exception {
        String sql = "INSERT INTO jdbc_smoke_test(marker, created_at) VALUES (?, ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, "jdbc-test");
            statement.setObject(2, LocalDateTime.now());
            statement.executeUpdate();
        }
    }

    private static void printTestRows(Connection connection) throws Exception {
        String sql = "SELECT id, marker, created_at FROM jdbc_smoke_test ORDER BY id";
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            System.out.println("Rows in jdbc_smoke_test:");
            while (resultSet.next()) {
                System.out.printf("  id=%d, marker=%s, created_at=%s%n",
                        resultSet.getLong("id"),
                        resultSet.getString("marker"),
                        resultSet.getTimestamp("created_at"));
            }
        }
    }
}
