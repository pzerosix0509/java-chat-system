package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import com.chatapp.common.security.PasswordHasher;
import com.chatapp.common.util.DbUtil;
import com.chatapp.common.dto.ProfileUpdate;
import com.chatapp.user.auth.AuthValidation;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.*;
import java.time.*;

record AdminUsers(DbUtil database, PasswordHasher passwords, ServerSessionManager sessions) {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(AdminUsers.class);
    static final String FIELDS="u.user_id,username,full_name,email,address,birth_date,gender,status,u.created_at,locked_until,moderation_reason";
    static final String PEOPLE="SELECT "+FIELDS+" FROM users u WHERE ";
    static final String TARGET="""
        EXISTS (SELECT FROM user_roles ur JOIN roles r USING(role_id) WHERE ur.user_id=u.user_id AND role_code='USER')
        AND NOT EXISTS (SELECT FROM user_roles ur JOIN roles r USING(role_id) WHERE ur.user_id=u.user_id AND role_code='ADMIN')
        """;

    void register(MessageRouter router) {
        for(String action:"LIST_USERS GET_USER CREATE_USER UPDATE_USER LOCK_USER UNLOCK_USER DELETE_USER RESET_PASSWORD LIST_FRIENDS LOGIN_HISTORY".split(" ")){
            router.register("ADMIN_"+action,(p,peer)->{
                try {
                    var result=database.inTransaction(db->execute(db,action,p));
                    if(action.matches("LOCK_USER|DELETE_USER|RESET_PASSWORD")) sessions.accountChanged(p.path("userId").asLong());
                    return result;
                } catch (AdminInput e) {
                    throw new Protocol.Failure(e.code, e.getMessage());
                } catch(IllegalArgumentException | DateTimeException e){
                    throw new Protocol.Failure("VALIDATION","Kiểm tra dữ liệu, trạng thái tài khoản và lý do.");
                } catch(SQLException e){
                    if("23505".equals(e.getSQLState())) throw new Protocol.Failure("DUPLICATE","Username hoặc email đã tồn tại.");
                    LOG.error("Admin operation {} failed (SQLSTATE {})", action, e.getSQLState());
                    throw new Protocol.Failure("DATABASE_ERROR","Không thể xử lý dữ liệu tài khoản.");
                }
            });
        }
    }

    static void releaseExpired(Connection db,String login) throws SQLException {
        update(db,"UPDATE users SET status='ACTIVE',locked_until=NULL,moderation_reason=NULL WHERE status='LOCKED' AND locked_until<=clock_timestamp() AND (?::text IS NULL OR username=? OR email=?)",login,login,login);
    }

    static void update(Connection db,String sql,Object... args) throws SQLException {
        try(var q=db.prepareStatement(sql)){
            for(int i=0;i<args.length;i++) q.setObject(i+1,args[i]);
            q.executeUpdate();
        }
    }

    // Explicit public projections only. PostgreSQL serializes timestamps with offsets.
    static ObjectNode rows(Connection db,String sql,Object... args) throws SQLException {
        var result=Protocol.object();
        var items=result.putArray("items");
        try(var q=db.prepareStatement("SELECT row_to_json(t) FROM ("+sql+") t")){
            for(int i=0;i<args.length;i++) q.setObject(i+1,args[i]);
            try(var r=q.executeQuery()){
                while(r.next()) items.add(JSON.readTree(r.getString(1)));
            } catch(java.io.IOException e){throw new SQLException(e);}
        }
        return result;
    }
    static final com.fasterxml.jackson.databind.ObjectMapper JSON=new com.fasterxml.jackson.databind.ObjectMapper();
    static final class AdminInput extends IllegalArgumentException {
        final String code;
        AdminInput(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    static void check(boolean ok){if(!ok) throw new IllegalArgumentException();}
    static String text(ObjectNode p,String key){
        check(p.path(key).isTextual());
        return p.get(key).textValue();
    }

    ObjectNode execute(Connection db,String action,ObjectNode p) throws SQLException {
        if(action.equals("LIST_USERS") || action.equals("GET_USER")) releaseExpired(db,null);
        var offsetNode = p.get("offset");
        check(offsetNode == null || (offsetNode.isIntegralNumber() && offsetNode.canConvertToInt()
            && offsetNode.intValue() >= 0));
        int offset = offsetNode == null ? 0 : offsetNode.intValue();
        if (action.equals("LIST_USERS")) {
            String keyword = p.path("keyword").asText("");
            String status = p.path("status").asText("");
            check(keyword.length() <= 150 && java.util.Set.of("", "ACTIVE", "LOCKED", "DELETED").contains(status));
            String direction = p.path("direction").asText("");
            String order = AdminRules.userOrder(p.path("sortBy").asText("CREATED"), direction);
            return rows(db, PEOPLE + TARGET + """
                AND (strpos(lower(username),lower(?))>0 OR strpos(lower(full_name),lower(?))>0)
                AND (?='' OR status=?) ORDER BY
                """ + order + " LIMIT %d OFFSET ?".formatted(com.chatapp.common.network.DomainRequest.ADMIN_PAGE_SIZE), keyword, keyword, status, status, offset);
        }
        long id=p.path("userId").asLong();
        if(p.has("userId")) check(p.get("userId").isIntegralNumber() && id>0);
        if(action.equals("LOGIN_HISTORY")) return LoginHistoryDao.page(db,id,p,offset);
        if(action.equals("CREATE_USER")){
            String pass=text(p,"password");
            check(AuthValidation.validateRegister(text(p,"fullName"),text(p,"username"),text(p,"email"),pass,pass).isEmpty());
            var created=AccountRepository.create(db,text(p,"username").trim(),text(p,"fullName").trim(),text(p,"email").trim(),passwords.hash(pass));
            if(created==null) throw new SQLException("Duplicate","23505");
            id=created.id();
        }
        var existing=rows(db,PEOPLE+TARGET+" AND u.user_id=? FOR UPDATE OF u",id).path("items").path(0);
        if (existing.isMissingNode()) throw new AdminInput("NOT_FOUND", "Không tìm thấy tài khoản User trong phạm vi quản lý.");
        if(action.equals("LIST_FRIENDS")) return FriendDao.page(db,id,offset);
        if(action.equals("GET_USER")) return (ObjectNode)existing;
        String status=existing.path("status").asText();
        if (!action.equals("CREATE_USER") && !AdminRules.permitsAction(status, action)) {
            throw new AdminInput("CONFLICT", "Trạng thái tài khoản đã thay đổi. Hãy tải lại danh sách.");
        }
        switch(action){
            case "CREATE_USER","UPDATE_USER" -> {
                check(text(p,"username").trim().equals(existing.path("username").asText()));
                String date=p.path("birthDate").asText("");
                var profile=new ProfileUpdate(text(p,"fullName"),p.path("address").asText(""),date.isEmpty()?null:LocalDate.parse(date),text(p,"gender"),text(p,"email"));
                check(AuthValidation.validateProfileUpdate(profile,LocalDate.now(ZoneOffset.UTC)).isEmpty());
                update(db,"UPDATE users SET full_name=?,address=?,birth_date=?,gender=?,email=? WHERE user_id=?",profile.fullName(),profile.address(),profile.birthDate(),profile.gender(),profile.email(),id);
                if(!profile.email().equals(existing.path("email").asText())) AccountRepository.invalidatePendingResetTokens(db,id);
            }
            case "LOCK_USER","DELETE_USER" -> {
                boolean lock=action.equals("LOCK_USER");
                String reason=text(p,"reason").strip();
                check(!reason.isBlank() && reason.length()<=500);
                OffsetDateTime until=lock && p.hasNonNull("until")?OffsetDateTime.parse(text(p,"until")):null;
                check(until==null || until.isAfter(OffsetDateTime.now()));
                update(db,"UPDATE users SET status=?,moderation_reason=?,locked_until=?,deleted_at=CASE WHEN ? THEN NULL ELSE now() END WHERE user_id=?",lock?"LOCKED":"DELETED",reason,until,lock,id);
                AccountRepository.invalidatePendingResetTokens(db,id);
            }
            case "UNLOCK_USER" -> {
                update(db,"UPDATE users SET status='ACTIVE',moderation_reason=NULL,locked_until=NULL WHERE user_id=?",id);
            }
            case "RESET_PASSWORD" -> {
                String pass=text(p,"password");
                check(AuthValidation.validateNewPassword(pass).isEmpty());
                try(var q=db.prepareStatement("SELECT password_hash FROM users WHERE user_id=?")){
                    q.setLong(1,id);
                    try(var r=q.executeQuery()){check(r.next() && !passwords.verify(pass,r.getString(1)));}
                }
                AccountRepository.updatePasswordHash(db,id,passwords.hash(pass));
                AccountRepository.invalidatePendingResetTokens(db,id);
                AccountRepository.endSessions(db,id);
            }
            default -> throw new IllegalArgumentException();
        }
        return (ObjectNode)rows(db,PEOPLE+"user_id=?",id).path("items").get(0);
    }
}