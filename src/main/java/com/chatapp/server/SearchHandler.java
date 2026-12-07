package com.chatapp.server;

import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.repository.FriendDao;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Handles authenticated user search requests. */
public final class SearchHandler {
    private static final Logger LOG = LoggerFactory.getLogger(SearchHandler.class);
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 50;

    private final AccountAuthService accountAuth;
    private final SearchService search;

    public SearchHandler(AccountAuthService accountAuth, SearchService search) {
        this.accountAuth = accountAuth;
        this.search = search;
    }

    public void registerHandlers(MessageRouter router) {
        router.register(DomainRequest.USER_SEARCH.name(), (payload, peer) -> {
            long requesterId = router.authenticatedUserId(peer);
            accountAuth.requireUserRole(requesterId);
            return search(requesterId, payload);
        });
        // SEARCH_USERS is kept as a wire-level alias for the existing User UI route.
        router.register("SEARCH_USERS", (payload, peer) -> {
            long requesterId = router.authenticatedUserId(peer);
            accountAuth.requireUserRole(requesterId);
            return search(requesterId, payload);
        });
    }

    private ObjectNode search(long requesterId, ObjectNode payload) throws Protocol.Failure {
        String keyword = firstText(payload, "keyword", "query", "username", "fullName");
        if (keyword == null || keyword.strip().isEmpty()) {
            throw new Protocol.Failure("VALIDATION", "Từ khóa tìm kiếm không được để trống.");
        }
        if (keyword.indexOf(0) >= 0 || keyword.strip().length() > 150) {
            throw new Protocol.Failure("VALIDATION", "Từ khóa tìm kiếm không hợp lệ.");
        }

        int page = integer(payload, "page", 0);
        int pageSize = integer(payload, "pageSize", integer(payload, "limit", DEFAULT_PAGE_SIZE));
        if (page < 0 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new Protocol.Failure("VALIDATION", "Phân trang không hợp lệ.");
        }

        try {
            FriendDao.SearchPage result = search.searchUsers(requesterId, keyword, page, pageSize);
            return toJson(result);
        } catch (IllegalArgumentException failure) {
            throw new Protocol.Failure("VALIDATION", "Tham số tìm kiếm không hợp lệ.");
        } catch (SQLException failure) {
            LOG.error("User search failed (SQLSTATE {})", failure.getSQLState());
            throw new Protocol.Failure("DATABASE", "Không thể tìm người dùng.");
        }
    }

    private static ObjectNode toJson(FriendDao.SearchPage result) {
        ObjectNode response = Protocol.object()
                .put("page", result.page())
                .put("pageSize", result.pageSize())
                .put("total", result.total())
                .put("hasNext", result.hasNext());
        var users = response.putArray("users");
        result.users().forEach(user -> users.addObject()
                .put("userId", user.userId())
                .put("username", user.username())
                .put("fullName", user.fullName())
                .put("relationship", user.relationship().name()));
        return response;
    }

    private static String firstText(ObjectNode payload, String... fields) {
        for (String field : fields) {
            var value = payload.get(field);
            if (value != null && value.isTextual()) return value.textValue();
        }
        return null;
    }

    private static int integer(ObjectNode payload, String field, int fallback) throws Protocol.Failure {
        var value = payload.get(field);
        if (value == null) return fallback;
        if (!value.canConvertToInt()) {
            throw new Protocol.Failure("VALIDATION", "Trường " + field + " không hợp lệ.");
        }
        return value.intValue();
    }
}
