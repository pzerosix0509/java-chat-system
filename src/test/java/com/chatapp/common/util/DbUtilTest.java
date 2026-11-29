package com.chatapp.common.util;

import static org.junit.jupiter.api.Assertions.*;

import com.chatapp.common.config.DatabaseConfig;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DbUtilTest {
    private final List<String> calls = new ArrayList<>();
    private String failingCall;

    private Connection connection() {
        return (Connection) Proxy.newProxyInstance(
            Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
            (proxy, method, arguments) -> {
                calls.add(method.getName());
                if (method.getName().equals(failingCall)) {
                    throw new SQLException("injected " + failingCall);
                }
                return null;
            }
        );
    }

    @Test void commitsResultAndClosesConnection() throws Exception {
        Connection connection = connection();
        int result = DbUtil.executeTransaction(connection, current -> {
            assertSame(connection, current);
            return 42;
        });
        assertEquals(42, result);
        assertEquals(List.of("setAutoCommit", "commit", "close"), calls);
    }

    @Test void sqlFailureRollsBackAndPreservesOriginalException() {
        SQLException failure = new SQLException("operation failed");
        assertSame(failure, assertThrows(SQLException.class,
            () -> DbUtil.executeTransaction(connection(), current -> { throw failure; })));
        assertEquals(List.of("setAutoCommit", "rollback", "close"), calls);
    }

    @Test void runtimeFailureRollsBack() {
        assertThrows(IllegalStateException.class,
            () -> DbUtil.executeTransaction(connection(), current -> {
                throw new IllegalStateException("operation failed");
            }));
        assertEquals(List.of("setAutoCommit", "rollback", "close"), calls);
    }

    @Test void errorRollsBack() {
        assertThrows(AssertionError.class,
            () -> DbUtil.executeTransaction(connection(), current -> { throw new AssertionError(); }));
        assertEquals(List.of("setAutoCommit", "rollback", "close"), calls);
    }

    @Test void rollbackFailureIsSuppressed() {
        failingCall = "rollback";
        SQLException failure = new SQLException("operation failed");
        assertSame(failure, assertThrows(SQLException.class,
            () -> DbUtil.executeTransaction(connection(), current -> { throw failure; })));
        assertEquals("injected rollback", failure.getSuppressed()[0].getMessage());
        assertEquals(List.of("setAutoCommit", "rollback", "close"), calls);
    }

    @Test void commitFailureRollsBack() {
        failingCall = "commit";
        assertThrows(SQLException.class,
            () -> DbUtil.executeTransaction(connection(), current -> 1));
        assertEquals(List.of("setAutoCommit", "commit", "rollback", "close"), calls);
    }

    @Test void beginFailureStillClosesConnection() {
        failingCall = "setAutoCommit";
        assertThrows(SQLException.class,
            () -> DbUtil.executeTransaction(connection(), current -> 1));
        assertEquals(List.of("setAutoCommit", "close"), calls);
    }

    @Test void poolCanBeCreatedAndClosedWithoutExternalDatabase() {
        var settings = new DatabaseConfig(
            "jdbc:postgresql://127.0.0.1:1/unused", "unused", "unused",
            "org.postgresql.Driver", 1
        );
        DbUtil pool = new DbUtil(settings);
        pool.close();
        assertThrows(SQLException.class, pool::getConnection);
    }
}
