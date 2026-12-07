package com.chatapp.server;
import java.sql.*;
import java.time.OffsetDateTime;
import com.fasterxml.jackson.databind.node.ObjectNode;

final class LoginHistoryDao {
    static ObjectNode page(Connection db,long id,ObjectNode p,int offset) throws SQLException {
        String order=p.path("ascending").asBoolean()?" ASC":" DESC";
        String keyword=p.path("keyword").asText("");
        return AdminUsers.rows(db,"""
            SELECT occurred_at,username_snapshot,full_name_snapshot,user_agent,ip_address,login_status,count(*) OVER() AS total
            FROM login_history WHERE (?=0 OR user_id=?)
            AND (strpos(lower(username_snapshot),lower(?))>0 OR strpos(lower(full_name_snapshot),lower(?))>0)
            AND occurred_at>=coalesce(?::timestamptz,'-infinity') AND occurred_at<coalesce(?::timestamptz,'infinity')
            ORDER BY occurred_at
            """+order+",login_id"+order+" LIMIT %d OFFSET ?".formatted(com.chatapp.common.network.DomainRequest.ADMIN_PAGE_SIZE),id,id,keyword,keyword,
            p.hasNonNull("from")?OffsetDateTime.parse(p.get("from").asText()):null,
            p.hasNonNull("to")?OffsetDateTime.parse(p.get("to").asText()):null,offset);
    }
}
