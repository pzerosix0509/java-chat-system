package com.chatapp.server;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.repository.GroupDao;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Handles authenticated group creation and membership administration. */
public final class GroupHandler {
    private static final Logger LOG = LoggerFactory.getLogger(GroupHandler.class);
    private final AccountAuthService accountAuth;
    private final GroupService groups;
    private final ServerSessionManager sessions;

    public GroupHandler(AccountAuthService accountAuth, GroupService groups, ServerSessionManager sessions) {
        this.accountAuth = accountAuth;
        this.groups = groups;
        this.sessions = sessions;
    }

    public void registerHandlers(MessageRouter router) {
        router.register(DomainRequest.GROUP_CREATE.name(), (payload, peer) -> create(router, payload, peer));
        router.register(DomainRequest.GROUP_LIST.name(), (payload, peer) -> list(router, peer));
        router.register(DomainRequest.GROUP_MEMBERS.name(), (payload, peer) -> members(router, payload, peer));
        router.register(DomainRequest.GROUP_RENAME.name(), (payload, peer) -> rename(router, payload, peer));
        router.register(DomainRequest.GROUP_ADD_MEMBER.name(), (payload, peer) -> change(router, payload, peer, Action.ADD));
        router.register(DomainRequest.GROUP_PROMOTE_MEMBER.name(), (payload, peer) -> change(router, payload, peer, Action.PROMOTE));
        router.register(DomainRequest.GROUP_REMOVE_MEMBER.name(), (payload, peer) -> change(router, payload, peer, Action.REMOVE));
        router.register(DomainRequest.GROUP_LEAVE.name(), (payload, peer) -> leave(router, payload, peer));
    }

    private ObjectNode create(MessageRouter router, ObjectNode payload, MessageRouter.Events peer) throws Protocol.Failure {
        long userId = user(router, peer);
        String name = text(payload, "groupName");
        JsonNode values = payload.path("memberUsernames");
        if (!values.isArray()) throw new Protocol.Failure("VALIDATION", "Danh sách thành viên không hợp lệ.");
        List<String> usernames = new ArrayList<>();
        values.forEach(value -> { if (value.isTextual()) usernames.add(value.textValue()); });
        try {
            if(payload.has("encrypted") && !payload.path("encrypted").isBoolean())throw new IllegalArgumentException("encrypted must be boolean");
            long id = groups.create(userId, sessions.boundSessionKey(userId, peer), name, usernames, payload.path("encrypted").asBoolean(false));
            sessions.groupChanged(id, "CREATED", userId);
            return Protocol.object().put("conversationId", id).put("groupName", name.strip());
        } catch (IllegalArgumentException failure) {
            throw new Protocol.Failure("VALIDATION", message(failure, "Không thể tạo nhóm."));
        } catch (com.chatapp.user.repository.MessageDao.Rejected failure) {
            throw new Protocol.Failure(failure.code,"Thành viên cần thiết lập khóa mã hóa trước khi tham gia nhóm mã hóa.");
        } catch (SQLException failure) {
            throw databaseFailure("Group create", failure);
        }
    }

    private ObjectNode list(MessageRouter router, MessageRouter.Events peer) throws Protocol.Failure {
        long userId = user(router, peer);
        try {
            ObjectNode result = Protocol.object();
            var rows = result.putArray("groups");
            groups.list(userId, sessions.boundSessionKey(userId, peer)).forEach(group -> rows.addObject()
                    .put("conversationId", group.conversationId())
                    .put("groupName", group.groupName())
                    .put("createdAt", group.createdAt())
                    .put("memberCount", group.memberCount())
                    .put("creatorId", group.creatorId())
                    .put("creatorUsername", group.creatorUsername())
                    .put("role", group.role())
                    .put("encrypted", group.encrypted()));
            return result;
        } catch (SQLException failure) { throw databaseFailure("Group list", failure); }
    }

    private ObjectNode members(MessageRouter router, ObjectNode payload, MessageRouter.Events peer) throws Protocol.Failure {
        long userId = user(router, peer);
        long conversationId = positive(payload, "conversationId");
        try {
            ObjectNode result = Protocol.object();
            var rows = result.putArray("members");
            groups.members(userId, sessions.boundSessionKey(userId, peer), conversationId).forEach(member -> rows.addObject()
                    .put("userId", member.userId()).put("username", member.username())
                    .put("fullName", member.fullName()).put("role", member.role())
                    .put("joinedAt", member.joinedAt()).put("online", member.online()));
            return result;
        } catch (IllegalArgumentException failure) {
            throw new Protocol.Failure("FORBIDDEN", message(failure, "Bạn không thuộc nhóm này."));
        } catch (SQLException failure) { throw databaseFailure("Group member list", failure); }
    }

    private ObjectNode rename(MessageRouter router, ObjectNode payload, MessageRouter.Events peer) throws Protocol.Failure {
        long userId = user(router, peer); long conversationId = positive(payload, "conversationId");
        try { groups.rename(userId, sessions.boundSessionKey(userId, peer), conversationId, text(payload, "groupName")); sessions.groupChanged(conversationId, "RENAMED", userId); return Protocol.object(); }
        catch (IllegalArgumentException failure) { throw new Protocol.Failure("FORBIDDEN", message(failure, "Không thể đổi tên nhóm.")); }
        catch (SQLException failure) { throw databaseFailure("Group rename", failure); }
    }

    private ObjectNode change(MessageRouter router, ObjectNode payload, MessageRouter.Events peer, Action action) throws Protocol.Failure {
        long userId = user(router, peer); long conversationId = positive(payload, "conversationId");
        long memberId = action == Action.ADD ? memberId(payload) : positive(payload, "userId");
        try {
            switch (action) {
                case ADD -> groups.addMember(userId, sessions.boundSessionKey(userId, peer), conversationId, memberId);
                case PROMOTE -> groups.promote(userId, sessions.boundSessionKey(userId, peer), conversationId, memberId);
                case REMOVE -> groups.remove(userId, sessions.boundSessionKey(userId, peer), conversationId, memberId);
            }
            sessions.groupChanged(conversationId, action.name(), memberId);
            return Protocol.object().put("conversationId", conversationId).put("userId", memberId);
        } catch (IllegalArgumentException failure) { throw new Protocol.Failure("FORBIDDEN", message(failure, "Không thể cập nhật thành viên.")); }
        catch (com.chatapp.user.repository.MessageDao.Rejected failure) { throw databaseFailure("Group membership change", failure); }
        catch (SQLException failure) { throw databaseFailure("Group membership change", failure); }
    }

    private ObjectNode leave(MessageRouter router, ObjectNode payload, MessageRouter.Events peer) throws Protocol.Failure {
        long userId = user(router, peer); long conversationId = positive(payload, "conversationId");
        try { groups.leave(userId, sessions.boundSessionKey(userId, peer), conversationId); sessions.groupChanged(conversationId, "LEFT", userId); return Protocol.object().put("conversationId", conversationId); }
        catch (IllegalArgumentException failure) { throw new Protocol.Failure("FORBIDDEN", message(failure, "Không thể rời nhóm.")); }
        catch (SQLException failure) { throw databaseFailure("Group leave", failure); }
    }

    private long user(MessageRouter router, MessageRouter.Events peer) throws Protocol.Failure {
        long id = router.authenticatedUserId(peer); accountAuth.requireUserRole(id); return id;
    }

    private static String text(ObjectNode payload, String field) throws Protocol.Failure {
        var value = payload.get(field);
        if (value == null || !value.isTextual()) throw new Protocol.Failure("VALIDATION", "Thiếu trường " + field + ".");
        return value.textValue();
    }

    private static long positive(ObjectNode payload, String field) throws Protocol.Failure {
        var value = payload.get(field);
        if (value == null || !value.canConvertToLong() || value.longValue() <= 0) throw new Protocol.Failure("VALIDATION", field + " không hợp lệ.");
        return value.longValue();
    }

    private long memberId(ObjectNode payload) throws Protocol.Failure {
        var id = payload.get("userId");
        if (id != null && id.canConvertToLong() && id.longValue() > 0) return id.longValue();
        try {
            return groups.activeUserId(text(payload, "username"));
        } catch (IllegalArgumentException failure) {
            throw new Protocol.Failure("VALIDATION", "Thành viên không hợp lệ.");
        } catch (SQLException failure) {
            throw databaseFailure("Group member lookup", failure);
        }
    }

    private static Protocol.Failure databaseFailure(String operation, SQLException failure) {
        if (failure instanceof com.chatapp.user.repository.MessageDao.Rejected denied)
            return new Protocol.Failure(denied.code, "Group access denied.");
        LOG.error("{} failed (SQLSTATE {})", operation, failure.getSQLState());
        return new Protocol.Failure("DATABASE", "Không thể cập nhật nhóm.");
    }

    private static String message(IllegalArgumentException failure, String fallback) {
        return failure.getMessage() == null || failure.getMessage().isBlank() ? fallback : failure.getMessage();
    }

    private enum Action { ADD, PROMOTE, REMOVE }
}
