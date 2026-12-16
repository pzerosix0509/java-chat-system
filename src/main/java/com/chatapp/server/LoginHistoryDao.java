package com.chatapp.server;
import java.sql.*;
import java.time.OffsetDateTime;
import com.fasterxml.jackson.databind.node.ObjectNode;

final class LoginHistoryDao {
    static ObjectNode page(Connection db,long id,ObjectNode p,int offset) throws SQLException {
        String order=p.path("ascending").asBoolean()?" ASC":" DESC";
        String keyword = p.has("keyword") ? AdminUsers.text(p, "keyword") : "";
        var from = date(p, "from");
        var to = date(p, "to");
        AdminUsers.check(keyword.length() <= 150 && keyword.indexOf(0) < 0
            && (from == null || to == null || from.isBefore(to)));
        return AdminUsers.rows(db,"""
            SELECT occurred_at,username_snapshot,full_name_snapshot,user_agent,ip_address,login_status,count(*) OVER() AS total
            FROM login_history WHERE (?=0 OR user_id=?)
            AND (strpos(lower(username_snapshot),lower(?))>0 OR strpos(lower(full_name_snapshot),lower(?))>0)
            AND occurred_at>=coalesce(?::timestamptz,'-infinity') AND occurred_at<coalesce(?::timestamptz,'infinity')
            ORDER BY occurred_at
            """+order+",login_id"+order+" LIMIT %d OFFSET ?".formatted(com.chatapp.common.network.DomainRequest.ADMIN_PAGE_SIZE),id,id,keyword,keyword,
            from, to, offset);
    }

    private static OffsetDateTime date(ObjectNode payload, String field) {
        return payload.hasNonNull(field) ? OffsetDateTime.parse(AdminUsers.text(payload, field)) : null;
    }
}
