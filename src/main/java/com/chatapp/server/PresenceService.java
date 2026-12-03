package com.chatapp.server;

import com.chatapp.common.util.DbUtil;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

final class PresenceService {
    private final DbUtil db;

    PresenceService(DbUtil db) { this.db = db; }

    Map<Long, String> visibleFriends(long user) throws SQLException {
        String sql = """
            SELECT u.user_id, u.username FROM friendships f JOIN users u ON u.user_id =
                CASE WHEN f.user_low_id = ? THEN f.user_high_id ELSE f.user_low_id END
            WHERE ? IN (f.user_low_id, f.user_high_id) AND u.status = 'ACTIVE'
            AND NOT EXISTS (SELECT 1 FROM user_blocks b WHERE
               (b.blocker_id = ? AND b.blocked_id = u.user_id) OR
               (b.blocked_id = ? AND b.blocker_id = u.user_id))
            ORDER BY u.username
            """;
        try (var conn = db.getConnection(); var q = conn.prepareStatement(sql)) {
            for (int i = 1; i <= 4; i++) q.setLong(i, user);
            var ids = new LinkedHashMap<Long, String>();
            try (var rows = q.executeQuery()) { while (rows.next()) ids.put(rows.getLong(1), rows.getString(2)); }
            return ids;
        }
    }
}
