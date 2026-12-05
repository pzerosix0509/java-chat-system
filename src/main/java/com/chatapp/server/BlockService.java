package com.chatapp.server;

import com.chatapp.common.util.DbUtil;
import com.chatapp.user.repository.BlockDao;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

/** Server-side block service. All block side effects share one transaction. */
public final class BlockService {
    private final DbUtil database;
    private final BlockDao blocks;

    public BlockService(DbUtil database) {
        this(database, new BlockDao());
    }

    public BlockService(DbUtil database, BlockDao blocks) {
        this.database = Objects.requireNonNull(database, "database");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
    }

    public BlockDao.BlockResult block(long blockerId, long blockedId) throws SQLException {
        return database.inTransaction(connection -> blocks.addBlock(connection, blockerId, blockedId));
    }

    public boolean unblock(long blockerId, long blockedId) throws SQLException {
        return database.inTransaction(connection -> blocks.removeBlock(connection, blockerId, blockedId));
    }

    public List<BlockDao.BlockedUser> listBlocked(long blockerId) throws SQLException {
        try (var connection = database.getConnection()) {
            return blocks.listBlocked(connection, blockerId);
        }
    }
}
