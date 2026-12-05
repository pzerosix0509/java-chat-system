package com.chatapp.server;

import com.chatapp.common.util.DbUtil;
import com.chatapp.user.repository.FriendDao;
import java.sql.SQLException;
import java.util.Objects;

/** Server-side application service for searching users visible to the requester. */
public final class SearchService {
    private final DbUtil database;
    private final FriendDao friends;

    public SearchService(DbUtil database) {
        this(database, new FriendDao());
    }

    public SearchService(DbUtil database, FriendDao friends) {
        this.database = Objects.requireNonNull(database, "database");
        this.friends = Objects.requireNonNull(friends, "friends");
    }

    public FriendDao.SearchPage searchUsers(
            long requesterId,
            String keyword,
            int page,
            int pageSize
    ) throws SQLException {
        if (keyword == null || keyword.strip().isEmpty()) {
            throw new IllegalArgumentException("keyword must not be blank");
        }
        try (var connection = database.getConnection()) {
            return friends.searchUsers(connection, requesterId, keyword, page, pageSize);
        }
    }
}
