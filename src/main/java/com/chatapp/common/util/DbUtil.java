package com.chatapp.common.util;

import java.sql.DriverManager;
import java.util.Properties;
import com.chatapp.common.config.DatabaseConfig;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;

/** Server-owned connection pool. Construct once at startup; close at shutdown. */
public final class DbUtil implements AutoCloseable {
    private final HikariDataSource dataSource;

    public DbUtil(DatabaseConfig database) {
        HikariConfig pool = new HikariConfig();
        pool.setJdbcUrl(database.url());
        pool.setUsername(database.username());
        pool.setPassword(database.password());
        pool.setDriverClassName(database.driver());
        pool.setMaximumPoolSize(database.maximumPoolSize());
        pool.setMinimumIdle(0);
        pool.setConnectionTimeout(5000);
        pool.setInitializationFailTimeout(-1);
        pool.setConnectionInitSql("SET TIME ZONE 'UTC'");
        pool.addDataSourceProperty("connectTimeout", "5");
        pool.addDataSourceProperty("socketTimeout", "30");
        dataSource = new HikariDataSource(pool);
    }

    /** Caller closes the connection with try-with-resources. */
    public Connection getConnection() throws SQLException {
        return dataSource.getConnection();
    }

    /** LISTEN is connection-scoped. Keep it out of the pool, including with a one-slot pool. */
    public Connection openNotificationConnection() throws SQLException {
        var properties = new Properties();
        properties.setProperty("user", dataSource.getUsername());
        properties.setProperty("password", dataSource.getPassword());
        properties.setProperty("connectTimeout", "5");
        return DriverManager.getConnection(dataSource.getJdbcUrl(), properties);
    }

    /** DAO methods in this operation must share the supplied connection. */
    public <T> T inTransaction(SqlWork<T> operation) throws SQLException {
        return executeTransaction(getConnection(), operation);
    }

    static <T> T executeTransaction(Connection connection, SqlWork<T> operation)
        throws SQLException {
        try (connection) {
            connection.setAutoCommit(false);
            try {
                T result = operation.execute(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException | Error failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        }
    }

    @Override
    public void close() {
        dataSource.close();
    }

    @FunctionalInterface
    public interface SqlWork<T> {
        T execute(Connection connection) throws SQLException;
    }
}
