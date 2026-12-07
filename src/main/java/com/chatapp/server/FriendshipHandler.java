package com.chatapp.server;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class FriendshipHandler {
    private static final Logger LOG = LoggerFactory.getLogger(FriendshipHandler.class);
    private final AccountAuthService auth;
    private final FriendshipService friendships;
    private final ServerSessionManager sessions;

    FriendshipHandler(AccountAuthService auth, FriendshipService friendships, ServerSessionManager sessions) {
        this.auth = auth;
        this.friendships = friendships;
        this.sessions = sessions;
    }

    void registerHandlers(MessageRouter router) {
        for (var type : new DomainRequest[]{DomainRequest.FRIEND_REQUEST, DomainRequest.FRIEND_REQUESTS_LIST,
                DomainRequest.FRIEND_ACCEPT, DomainRequest.FRIEND_REJECT, DomainRequest.FRIEND_REMOVE}) {
            router.register(type.name(), (payload, peer) -> handle(type, router.authenticatedUserId(peer), payload));
        }
    }

    private ObjectNode handle(DomainRequest type, long actor, ObjectNode payload) throws Protocol.Failure {
        auth.requireUserRole(actor);
        try {
            return switch (type) {
                case FRIEND_REQUEST -> {
                    long target = positiveId(payload, "userId");
                    long requestId = friendships.request(actor, target);
                    sessions.friendshipChanged(actor, target);
                    yield Protocol.object().put("requestId", requestId);
                }
                case FRIEND_REQUESTS_LIST -> list(actor);
                case FRIEND_ACCEPT, FRIEND_REJECT -> {
                    long requestId = positiveId(payload, "requestId");
                    long sender = friendships.respond(actor, requestId, type == DomainRequest.FRIEND_ACCEPT);
                    sessions.friendshipChanged(actor, sender);
                    yield Protocol.object().put("requestId", requestId);
                }
                case FRIEND_REMOVE -> {
                    long target = positiveId(payload, "userId");
                    friendships.unfriend(actor, target);
                    sessions.friendshipChanged(actor, target);
                    yield Protocol.object().put("userId", target);
                }
                default -> throw new IllegalArgumentException("Unsupported friendship request");
            };
        } catch (FriendshipService.Rejected failure) {
            throw new Protocol.Failure(failure.code, failure.getMessage());
        } catch (SQLException failure) {
            LOG.error("Friendship operation {} failed (SQLSTATE {})", type, failure.getSQLState());
            throw new Protocol.Failure("DATABASE", "Không thể xử lý thao tác kết bạn.");
        }
    }

    private ObjectNode list(long receiver) throws SQLException {
        ObjectNode result = Protocol.object();
        var requests = result.putArray("requests");
        friendships.listIncoming(receiver).forEach(row -> requests.addObject()
                .put("requestId", row.requestId()).put("senderId", row.senderId())
                .put("username", row.username()).put("fullName", row.fullName())
                .put("createdAt", row.createdAt().toString()));
        return result;
    }

    static long positiveId(ObjectNode payload, String field) throws Protocol.Failure {
        var value = payload.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new Protocol.Failure("VALIDATION", field + " không hợp lệ.");
        }
        return value.longValue();
    }
}
