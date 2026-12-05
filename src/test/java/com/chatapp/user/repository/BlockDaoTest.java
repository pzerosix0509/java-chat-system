package com.chatapp.user.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;

class BlockDaoTest {
    @Test
    void validatesBlockIdsWithoutTouchingTheDatabase() {
        var dao = new BlockDao();

        assertThrows(IllegalArgumentException.class, () -> dao.addBlock(null, 0, 2));
        assertThrows(IllegalArgumentException.class, () -> dao.addBlock(null, 2, 0));
        assertThrows(IllegalArgumentException.class, () -> dao.addBlock(null, 2, 2));
    }

    @Test
    void listQueryOnlySelectsActiveUsersBlockedByTheRequester() throws Exception {
        String[] sql = new String[1];
        Connection connection = connection(sql);

        assertTrue(new BlockDao().listBlocked(connection, 42).isEmpty());

        assertTrue(sql[0].contains("b.blocker_id = ?"));
        assertTrue(sql[0].contains("u.status = 'ACTIVE'"));
        assertTrue(sql[0].contains("u.user_id = b.blocked_id"));
        assertTrue(sql[0].contains("u.user_id, u.username, u.full_name"));
    }

    private static Connection connection(String[] capturedSql) {
        ResultSet result = (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(), new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "next" -> false;
                    default -> defaultValue(method.getReturnType());
                });
        PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(), new Class<?>[]{PreparedStatement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "executeQuery" -> result;
                    default -> defaultValue(method.getReturnType());
                });
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("prepareStatement")) {
                        capturedSql[0] = (String) args[0];
                        return statement;
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0F;
        if (type == double.class) return 0D;
        if (type == char.class) return '\0';
        return null;
    }
}
