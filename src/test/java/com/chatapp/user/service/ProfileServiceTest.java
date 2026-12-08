package com.chatapp.user.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.chatapp.common.dto.UserProfile;
import com.chatapp.common.network.Protocol;
import com.chatapp.user.auth.AuthFailure;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.time.LocalDate;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ProfileServiceTest {
    @Test
    void requestsTheSelectedFriendByFullWidthIdAndReadsTheProfile() {
        var response = profileResponse("2000-02-29");
        response.withObject("/result").put("address", "Hà Nội");
        var service = new ProfileService((type, payload) -> {
            assertEquals("FRIEND_PROFILE_GET", type);
            assertEquals(Protocol.object().put("friendId", Long.MAX_VALUE), payload);
            return CompletableFuture.completedFuture(response);
        });

        assertEquals(new UserProfile("friend", "Test Friend", "Hà Nội",
                LocalDate.of(2000, 2, 29), "Nam", "friend@example.test"),
                service.loadFriendProfile(Long.MAX_VALUE).join());
    }

    @Test
    void acceptsNullAddressAndBirthDate() {
        var service = new ProfileService((type, payload) ->
                CompletableFuture.completedFuture(profileResponse(null)));

        assertEquals(new UserProfile("friend", "Test Friend", null, null, "Nam", "friend@example.test"),
                service.loadFriendProfile(2).join());
    }

    @ParameterizedTest
    @ValueSource(strings = {"username", "fullName", "gender", "email"})
    void rejectsProfilesMissingRequiredFields(String field) {
        var response = profileResponse(null);
        response.withObject("/result").remove(field);
        var service = new ProfileService((type, payload) -> CompletableFuture.completedFuture(response));

        assertEquals("MALFORMED", failureFrom(service.loadFriendProfile(2)).code());
    }

    @Test
    void rejectsAnInvalidBirthDate() {
        var service = new ProfileService((type, payload) ->
                CompletableFuture.completedFuture(profileResponse("2001-02-29")));

        assertEquals("MALFORMED", failureFrom(service.loadFriendProfile(2)).code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"NOT_FRIENDS", "BLOCKED"})
    void preservesFriendshipRejectionsFromTheServer(String code) {
        var rejection = new Protocol.Failure(code, "Không thể xem hồ sơ.");
        var service = new ProfileService((type, payload) ->
                CompletableFuture.failedFuture(new CompletionException(rejection)));

        var failure = failureFrom(service.loadFriendProfile(2));

        assertEquals(code, failure.code());
        assertEquals(rejection.getMessage(), failure.getMessage());
    }

    @ParameterizedTest
    @MethodSource("transportFailures")
    void classifiesTransportFailures(Throwable cause, String code) {
        var service = new ProfileService((type, payload) -> CompletableFuture.failedFuture(cause));

        assertEquals(code, failureFrom(service.loadFriendProfile(2)).code());
    }

    private static Stream<Arguments> transportFailures() {
        return Stream.of(Arguments.of(new TimeoutException(), "TIMEOUT"),
                Arguments.of(new IOException(), "NETWORK"));
    }

    private static ObjectNode profileResponse(String birthDate) {
        var response = Protocol.object();
        response.putObject("result")
                .put("username", "friend")
                .put("fullName", "Test Friend")
                .putNull("address")
                .put("birthDate", birthDate)
                .put("gender", "Nam")
                .put("email", "friend@example.test");
        return response;
    }

    private static AuthFailure failureFrom(CompletableFuture<?> future) {
        var failure = assertThrows(CompletionException.class, future::join);
        return assertInstanceOf(AuthFailure.class, failure.getCause());
    }
}
