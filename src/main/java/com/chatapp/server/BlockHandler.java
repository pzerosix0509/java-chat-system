package com.chatapp.server;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.repository.BlockDao;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Handles authenticated add/remove block requests. */
public final class BlockHandler {
    private static final Logger LOG = LoggerFactory.getLogger(BlockHandler.class);

    private final AccountAuthService accountAuth;
    private final BlockService blocks;

    private final ServerSessionManager sessions;

    public BlockHandler(AccountAuthService accountAuth, BlockService blocks, ServerSessionManager sessions) {
        this.accountAuth = accountAuth;
        this.blocks = blocks;
        this.sessions = sessions;
    }

    public void registerHandlers(MessageRouter router) {
        router.register(DomainRequest.BLOCK_ADD.name(), (payload, peer) ->
                change(router.authenticatedUserId(peer), payload, true));
        router.register(DomainRequest.BLOCK_REMOVE.name(), (payload, peer) ->
                change(router.authenticatedUserId(peer), payload, false));
        router.register(DomainRequest.BLOCK_LIST.name(), (payload, peer) ->
                list(router.authenticatedUserId(peer)));
    }

    private ObjectNode change(long blockerId, ObjectNode payload, boolean add) throws Protocol.Failure {
        accountAuth.requireUserRole(blockerId);
        long blockedId = FriendshipHandler.positiveId(payload, "userId");
        try {
            if (add) {
                BlockDao.BlockResult result = blocks.block(blockerId, blockedId);
                if (result == BlockDao.BlockResult.TARGET_NOT_FOUND) {
                    throw new Protocol.Failure("NOT_FOUND", "Không thể block tài khoản này.");
                }
                sessions.friendshipChanged(blockerId, blockedId);
                return Protocol.object().put("blockedUserId", blockedId).put("blocked", true);
            }

            if (blocks.unblock(blockerId, blockedId)) sessions.friendshipChanged(blockerId, blockedId);
            return Protocol.object().put("blockedUserId", blockedId).put("blocked", false);
        } catch (IllegalArgumentException failure) {
            throw new Protocol.Failure("VALIDATION", "Tài khoản cần block không hợp lệ.");
        } catch (SQLException failure) {
            LOG.error("Block operation failed (SQLSTATE {})", failure.getSQLState());
            throw new Protocol.Failure("DATABASE", "Không thể cập nhật trạng thái block.");
        }
    }

    private ObjectNode list(long blockerId) throws Protocol.Failure {
        accountAuth.requireUserRole(blockerId);
        try {
            ObjectNode response = Protocol.object();
            var users = response.putArray("users");
            blocks.listBlocked(blockerId).forEach(user -> users.addObject()
                    .put("userId", user.userId())
                    .put("username", user.username())
                    .put("fullName", user.fullName()));
            return response;
        } catch (SQLException failure) {
            LOG.error("Blocked-user list failed (SQLSTATE {})", failure.getSQLState());
            throw new Protocol.Failure("DATABASE", "Không thể tải danh sách đã block.");
        }
    }
}
