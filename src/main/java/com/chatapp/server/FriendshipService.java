package com.chatapp.server;

import com.chatapp.common.constant.FriendRelationship;
import com.chatapp.common.constant.RequestStatus;
import com.chatapp.common.util.DbUtil;
import com.chatapp.user.repository.FriendRequestDao;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

final class FriendshipService {
    static final class Rejected extends SQLException {
        final String code;

        Rejected(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private final DbUtil database;
    private final FriendRequestDao requests;

    FriendshipService(DbUtil database) {
        this(database, new FriendRequestDao());
    }

    FriendshipService(DbUtil database, FriendRequestDao requests) {
        this.database = database;
        this.requests = requests;
    }

    long request(long actor, long target) throws SQLException {
        validatePair(actor, target);
        return database.inTransaction(connection -> {
            requireActivePair(connection, actor, target);
            checkNewRequest(requests.isBlocked(connection, actor, target),
                    requests.relationship(connection, actor, target));
            return requests.insertRequest(connection, actor, target);
        });
    }

    List<FriendRequestDao.Incoming> listIncoming(long receiver) throws SQLException {
        try (var connection = database.getConnection()) {
            return requests.listIncoming(connection, receiver);
        }
    }

    long respond(long receiver, long requestId, boolean accept) throws SQLException {
        return database.inTransaction(connection -> respond(connection, receiver, requestId, accept));
    }

    long respond(Connection connection, long receiver, long requestId, boolean accept) throws SQLException {
        long sender = requests.senderForReceiver(connection, requestId, receiver);
        if (sender == 0) throw new Rejected("NOT_FOUND", "Không tìm thấy lời mời kết bạn.");
        requireActivePair(connection, receiver, sender);
        if (requests.isBlocked(connection, receiver, sender)) throw blocked();

        // The update checks both ownership and PENDING again after locking the pair.
        var status = accept ? RequestStatus.ACCEPTED : RequestStatus.REJECTED;
        if (!requests.respond(connection, requestId, receiver, status)) {
            throw new Rejected("REQUEST_RESOLVED", "Lời mời này đã được xử lý.");
        }
        if (accept) requests.insertFriendship(connection, receiver, sender);
        return sender;
    }

    void requireFriendshipLocked(Connection connection, long actor, long target) throws SQLException {
        validatePair(actor, target);

        requireActivePair(connection, actor, target);

        if (requests.isBlocked(connection, actor, target)){
            throw blocked();
        }

        if (requests.relationship(connection, actor, target) != FriendRelationship.FRIEND){
            throw new Rejected(
                    "NOT_FRIENDS",
                    "Hai tài khoản không phải bạn bè."
            );
        }
    }

    void unfriend(long actor, long target) throws SQLException {
        validatePair(actor, target);
        database.inTransaction(connection -> {
            unfriend(connection, actor, target);
            return null;
        });
    }

    void unfriend(Connection connection, long actor, long target) throws SQLException {
        requireActivePair(connection, actor, target);
        if (!requests.deleteFriendship(connection, actor, target)) {
            throw new Rejected("NOT_FRIENDS", "Hai tài khoản hiện không phải bạn bè.");
        }
    }

    private void requireActivePair(Connection connection, long actor, long target) throws SQLException {
        if (!requests.lockActiveUsers(connection, actor, target)) {
            throw new Rejected("NOT_FOUND", "Không tìm thấy tài khoản đang hoạt động.");
        }
    }

    private static Rejected blocked() {
        return new Rejected("BLOCKED", "Không thể kết bạn với tài khoản này.");
    }

    static void validatePair(long actor, long target) throws Rejected {
        if (actor <= 0 || target <= 0 || actor == target) {
            throw new Rejected("VALIDATION", "Tài khoản được chọn không hợp lệ.");
        }
    }

    static void checkNewRequest(boolean blocked, FriendRelationship relationship) throws Rejected {
        if (blocked) throw blocked();
        switch (relationship) {
            case FRIEND -> throw new Rejected("ALREADY_FRIENDS", "Hai tài khoản đã là bạn bè.");
            case OUTGOING -> throw new Rejected("REQUEST_PENDING", "Lời mời kết bạn đang chờ phản hồi.");
            case INCOMING -> throw new Rejected("REQUEST_PENDING", "Người này đã gửi lời mời cho bạn.");
            case NONE -> { }
        }
    }
}
