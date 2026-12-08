package com.chatapp.server;

import com.chatapp.common.network.Protocol;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.chatapp.common.dto.UserProfile;
import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.util.DbUtil;
import java.sql.Connection;
import java.sql.SQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.chatapp.common.dto.ProfileUpdate;
import com.chatapp.user.auth.AuthValidation;
import com.chatapp.server.FriendshipService;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import org.postgresql.util.PSQLException;

final class UserProfileHandler {
    private static final Logger LOG = LoggerFactory.getLogger(UserProfileHandler.class);
    private final AccountAuthService accountAuth;
    private final DbUtil database;
    private final FriendshipService friendships;

    UserProfileHandler(AccountAuthService accountAuth, DbUtil database, FriendshipService friendships) {
        this.accountAuth = accountAuth;
        this.database = database;
        this.friendships = friendships;
    }

    private long requireProfileUserId(MessageRouter router, MessageRouter.Events peer) throws Protocol.Failure {
        long userId = router.authenticatedUserId(peer);
        accountAuth.requireUserRole(userId);

        return userId;
    }

    void registerHandlers(MessageRouter router) {
        router.register(DomainRequest.AUTH_PROFILE_GET.name(),
                (payload, peer) -> readProfile(requireProfileUserId(router, peer)));
        router.register(DomainRequest.AUTH_PROFILE_UPDATE.name(),
                (payload, peer) -> updateProfile(requireProfileUserId(router, peer), payload));
        router.register(DomainRequest.FRIEND_PROFILE_GET.name(),
                (payload, peer) -> readFriendProfile(requireProfileUserId(router, peer), payload));
    }

    private static ObjectNode toFriendProfileJson (UserProfile profile) {
        return toProfileJson(profile);
    }

    private static long readFriendProfilePayload(ObjectNode payload) throws Protocol.Failure {
        JsonNode node = payload.path("friendId");

        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() <= 0){
            throw new Protocol.Failure(
                    "VALIDATION",
                    "Id người dùng không hợp lệ"
            );
        }

        return node.longValue();
    }

    private ObjectNode readFriendProfile(long actorId, ObjectNode payload) throws Protocol.Failure {
        long friendId = readFriendProfilePayload(payload);
        try {
            return database.inTransaction(connection -> {
                friendships.requireFriendshipLocked(
                        connection, actorId, friendId
                );

                UserProfile friendProfile = AccountRepository
                        .findProfileByUserId(connection, friendId)
                        .orElseThrow(() -> new SQLException(
                                "Không tìm thấy profile."
                        ));
                return toFriendProfileJson(friendProfile);
            });
        } catch (FriendshipService.Rejected e){
            throw new Protocol.Failure(
                    e.code,
                    e.getMessage()
            );
        } catch (SQLException e) {
            throw new Protocol.Failure(
                    "DATABASE",
                    "Không thể đọc hồ sơ."
            );
        }
    }

    private ObjectNode readProfile(long userId) throws Protocol.Failure {
        try (Connection connection = database.getConnection()) {
            UserProfile profile = AccountRepository.findProfileByUserId(connection, userId).orElseThrow(SessionCredential::invalid);
            return toProfileJson(profile);
        } catch (SQLException failure) {
            LOG.error("Profile query failed (SQLSTATE {})", failure.getSQLState());
            throw new Protocol.Failure("DATABASE", "Không thể đọc hồ sơ.");
        }
    }

    private static ObjectNode toProfileJson(UserProfile profile) {
        return Protocol.object()
                .put("username", profile.username())
                .put("fullName", profile.fullname())
                .put("address", profile.address())
                .put("birthDate", profile.birthDate() == null
                        ? null
                        : profile.birthDate().toString())
                .put("gender", profile.gender())
                .put("email", profile.email());
    }

    private static ProfileUpdate readUpdatePayload(ObjectNode payload)
        throws Protocol.Failure {
        String fullName = readTextField(payload, "fullName", false);
        String address = readTextField(payload, "address", true);
        String birthDateText = readTextField(payload, "birthDate", true);
        String gender = readTextField(payload, "gender", false);
        String email = readTextField(payload, "email", false);

        LocalDate birthDate = null;

        if (birthDateText != null) {
            if (!birthDateText.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                throw new Protocol.Failure("VALIDATION", "Ngày sinh phải theo dạng YYYY-MM-DD.");
            }

            try {
                birthDate = LocalDate.parse(birthDateText);
            } catch (DateTimeParseException failure) {
                throw new Protocol.Failure("VALIDATION", "Ngày sinh không hợp lệ.");
            }
        }

        return new ProfileUpdate(fullName, address, birthDate, gender, email);
    }

    private static String readTextField(
            ObjectNode payload, String field, boolean nullable
    ) throws Protocol.Failure {
        JsonNode node = payload.get(field);

        if (node == null) {
            throw new Protocol.Failure("VALIDATION", "Thiếu trường " + field + ".");
        }

        if (nullable && node.isNull()) {
            return null;
        }

        String value = node.textValue();
        if (value == null || value.indexOf(0) >= 0) {
            throw new Protocol.Failure("VALIDATION", "Trường " + field + " không hợp lệ.");
        }

        return value;
    }

    private ObjectNode updateProfile(long userId, ObjectNode payload) throws Protocol.Failure {
        ProfileUpdate update = readUpdatePayload(payload);
        var validationError = AuthValidation.validateProfileUpdate(update, LocalDate.now());

        if (validationError.isPresent()) {
            throw new Protocol.Failure("VALIDATION", validationError.get());
        }

        try {
            var saved = database.inTransaction(
                    connection -> AccountRepository.updateProfile(connection, userId, update)
            );

            return toProfileJson(saved.orElseThrow(SessionCredential::invalid));
        } catch (SQLException failure) {
            if (failure instanceof PSQLException postgres
                    && "23505".equals(postgres.getSQLState())
                    && postgres.getServerErrorMessage() != null
                    && "uq_users_email".equals(postgres.getServerErrorMessage().getConstraint())) {
                throw new Protocol.Failure(
                        "DUPLICATE_EMAIL",
                        "Email này đã được tài khoản khác sử dụng."
                );
            }

            LOG.error("Profile update failed (SQLSTATE {})", failure.getSQLState());
            throw new Protocol.Failure("DATABASE", "Không thể lưu hồ sơ.");
        }
    }
}
