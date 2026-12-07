package com.chatapp.server;
import java.sql.*;
import com.fasterxml.jackson.databind.node.ObjectNode;

final class FriendDao {
    static ObjectNode page(Connection db,long id,int offset) throws SQLException {
        return AdminUsers.rows(db,"SELECT "+AdminUsers.FIELDS+"""
            ,f.created_at AS connected FROM friendships f JOIN users u
            ON u.user_id=CASE WHEN user_low_id=? THEN user_high_id ELSE user_low_id END
            WHERE (user_low_id=? OR user_high_id=?) AND status<>'DELETED'
            ORDER BY u.user_id LIMIT %d OFFSET ?
            """.formatted(com.chatapp.common.network.DomainRequest.ADMIN_PAGE_SIZE),id,id,id,offset);
    }
}
