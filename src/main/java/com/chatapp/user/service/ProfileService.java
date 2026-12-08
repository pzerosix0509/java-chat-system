package com.chatapp.user.service;

import com.chatapp.common.dto.UserProfile;
import com.chatapp.common.network.DomainRequest;
import com.chatapp.common.network.HeartbeatTask;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.chatapp.common.dto.ProfileUpdate;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;


public final class ProfileService {
    private final HeartbeatTask transport;

    public ProfileService(HeartbeatTask transport) {
        this.transport = transport;
    }

    public CompletableFuture<UserProfile> loadProfile() {
        return requestProfile(DomainRequest.AUTH_PROFILE_GET, Protocol.object());
    }

    public CompletableFuture<UserProfile> loadFriendProfile(long friendId) {
        return requestProfile(DomainRequest.FRIEND_PROFILE_GET, Protocol.object().put("friendId", friendId));
    }

    private CompletableFuture<UserProfile> requestProfile(
            DomainRequest type,
            ObjectNode payload
    ) {
        return transport.request(type.name(), payload).handle((response, failure) -> {
            if (failure != null) {
                while (failure instanceof CompletionException wrapper && wrapper.getCause() != null) {
                    failure = wrapper.getCause();
                }
                throw toAuthFailure(failure);
            }
            return readProfile(response.path("result"));
        });
    }

    public CompletableFuture<UserProfile> updateProfile(ProfileUpdate update) {
        LocalDate birthDate = update.birthDate();

        ObjectNode payload = Protocol.object()
                .put("fullName", update.fullName())
                .put("address", update.address())
                .put("birthDate", birthDate == null ? null : birthDate.toString())
                .put("gender", update.gender())
                .put("email", update.email());

        return requestProfile(DomainRequest.AUTH_PROFILE_UPDATE, payload);
    }

    private static UserProfile readProfile (JsonNode result) {
        String username = result.path("username").textValue();
        String fullName = result.path("fullName").textValue();
        String gender = result.path("gender").textValue();
        String email = result.path("email").textValue();

        if (username == null || fullName == null || gender == null || email == null) {
            throw new AuthFailure("MALFORMED", "Phản hồi hồ sơ không hợp lệ.");
        }

        String birthDateText = result.path("birthDate").textValue();
        LocalDate birthDate;
        try {
            birthDate = birthDateText == null ? null : LocalDate.parse(birthDateText);
        } catch (DateTimeParseException failure) {
            throw new AuthFailure("MALFORMED", "Ngày sinh trong hồ sơ không hợp lệ.");
        }

        return new UserProfile(
                username,
                fullName,
                result.path("address").textValue(),
                birthDate,
                gender,
                email
        );
    }

    private static AuthFailure toAuthFailure(Throwable failure) {
        if (failure instanceof Protocol.Failure remote) {
            return new AuthFailure(remote.code(), remote.getMessage());
        }
        if (failure instanceof TimeoutException) {
            return new AuthFailure("TIMEOUT", "Server không phản hồi kịp thời.");
        }
        return new AuthFailure("NETWORK", "Không thể kết nối đến server.");
    }
}
