package com.chatapp.server;

import static org.junit.jupiter.api.Assertions.*;

import com.chatapp.common.constant.FriendRelationship;
import com.chatapp.common.constant.RequestStatus;
import com.chatapp.user.repository.FriendRequestDao;
import com.chatapp.common.network.Protocol;
import java.sql.Connection;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class FriendshipServiceTest {
    @ParameterizedTest
    @MethodSource("newRequestDecisions")
    void newRequestDecision(boolean blocked, FriendRelationship relationship, String code) {
        if (code == null) {
            assertDoesNotThrow(() -> FriendshipService.checkNewRequest(blocked, relationship));
        } else {
            var rejected = assertThrows(FriendshipService.Rejected.class,
                    () -> FriendshipService.checkNewRequest(blocked, relationship));
            assertEquals(code, rejected.code);
        }
    }

    private static Stream<Arguments> newRequestDecisions() {
        return Stream.concat(
                Stream.of(Arguments.of(false, FriendRelationship.NONE, null),
                          Arguments.of(false, FriendRelationship.FRIEND, "ALREADY_FRIENDS"),
                          Arguments.of(false, FriendRelationship.OUTGOING, "REQUEST_PENDING"),
                          Arguments.of(false, FriendRelationship.INCOMING, "REQUEST_PENDING")),
                Stream.of(FriendRelationship.values()).map(state -> Arguments.of(true, state, "BLOCKED")));
    }

    @Test
    void validatesPositiveDistinctUsersAndFullWidthWireIds() throws Exception {
        assertDoesNotThrow(() -> FriendshipService.validatePair(1, Long.MAX_VALUE));
        for (long[] pair : new long[][]{{0, 1}, {1, 0}, {-1, 1}, {1, 1}}) {
            var rejected = assertThrows(FriendshipService.Rejected.class,
                    () -> FriendshipService.validatePair(pair[0], pair[1]));
            assertEquals("VALIDATION", rejected.code);
        }
        assertEquals(Long.MAX_VALUE, FriendshipHandler.positiveId(
                Protocol.object().put("requestId", Long.MAX_VALUE), "requestId"));
        for (var payload : Stream.of(Protocol.object(), Protocol.object().put("requestId", 0),
                Protocol.object().put("requestId", 1.5), Protocol.object().put("requestId", "1"),
                Protocol.object().put("requestId", java.math.BigInteger.valueOf(Long.MAX_VALUE).add(java.math.BigInteger.ONE)))
                .toList()) {
            var failure = assertThrows(Protocol.Failure.class,
                    () -> FriendshipHandler.positiveId(payload, "requestId"));
            assertEquals("VALIDATION", failure.code());
        }
    }

    @ParameterizedTest
    @MethodSource("responseDecisions")
    void onlyReceiverMayResolvePendingRequests(long actor, RequestStatus initial,
            boolean actorBlocksSender, boolean senderBlocksActor, boolean accept, String code) throws Exception {
        var repository = new FakeRequests(initial, actorBlocksSender, senderBlocksActor);
        var service = new FriendshipService(null, repository);

        if (code == null) {
            assertEquals(1, service.respond(null, actor, 42, accept));
            assertEquals(accept ? RequestStatus.ACCEPTED : RequestStatus.REJECTED, repository.status);
            assertEquals(accept, repository.friends);
        } else {
            var rejection = assertThrows(FriendshipService.Rejected.class,
                    () -> service.respond(null, actor, 42, accept));
            assertEquals(code, rejection.code);
            assertEquals(initial, repository.status);
            assertFalse(repository.friends);
        }
    }

    private static Stream<Arguments> responseDecisions() {
        var pending = RequestStatus.PENDING;
        return Stream.of(
                Arguments.of(2, pending, false, false, true, null),
                Arguments.of(2, pending, false, false, false, null),
                Arguments.of(1, pending, false, false, true, "NOT_FOUND"),
                Arguments.of(3, pending, false, false, false, "NOT_FOUND"),
                Arguments.of(2, pending, true, false, true, "BLOCKED"),
                Arguments.of(2, pending, false, true, false, "BLOCKED"),
                Arguments.of(2, RequestStatus.ACCEPTED, false, false, true, "REQUEST_RESOLVED"),
                Arguments.of(2, RequestStatus.REJECTED, false, false, true, "REQUEST_RESOLVED"),
                Arguments.of(2, RequestStatus.CANCELLED, false, false, false, "REQUEST_RESOLVED"));
    }

    @Test
    void unfriendOnlyRemovesExistingFriendship() throws Exception {
        var repository = new FakeRequests(RequestStatus.ACCEPTED, false, false);
        repository.friends = true;
        var service = new FriendshipService(null, repository);
        service.unfriend(null, 2, 1);
        assertFalse(repository.friends);
        assertEquals(RequestStatus.ACCEPTED, repository.status);
        assertEquals("NOT_FRIENDS", assertThrows(FriendshipService.Rejected.class,
                () -> service.unfriend(null, 2, 1)).code);
    }

    @Test
    void allowsProfileAccessForActiveUnblockedFriends() {
        var repository = new FakeRequests(RequestStatus.ACCEPTED, false, false);
        repository.relationship = FriendRelationship.FRIEND;
        var service = new FriendshipService(null, repository);

        assertDoesNotThrow(() -> service.requireFriendshipLocked(null, 1, 2));
        assertDoesNotThrow(() -> service.requireFriendshipLocked(null, 2, 1));
    }

    @ParameterizedTest
    @EnumSource(value = FriendRelationship.class, names = "FRIEND", mode = EnumSource.Mode.EXCLUDE)
    void deniesProfileAccessWithoutAnAcceptedFriendship(FriendRelationship relationship) {
        var repository = new FakeRequests(RequestStatus.PENDING, false, false);
        repository.relationship = relationship;
        var service = new FriendshipService(null, repository);

        var rejection = assertThrows(FriendshipService.Rejected.class,
                () -> service.requireFriendshipLocked(null, 1, 2));

        assertEquals("NOT_FRIENDS", rejection.code);
    }

    @ParameterizedTest
    @MethodSource("profileAccessDenials")
    void deniesProfileAccessForInvalidInactiveOrBlockedAccounts(long target,
            boolean receiverBlocksSender, boolean senderBlocksReceiver, String code) {
        var repository = new FakeRequests(RequestStatus.ACCEPTED, receiverBlocksSender, senderBlocksReceiver);
        repository.relationship = FriendRelationship.FRIEND;
        var service = new FriendshipService(null, repository);

        var rejection = assertThrows(FriendshipService.Rejected.class,
                () -> service.requireFriendshipLocked(null, 1, target));

        assertEquals(code, rejection.code);
    }

    private static Stream<Arguments> profileAccessDenials() {
        return Stream.of(
                Arguments.of(0, false, false, "VALIDATION"),
                Arguments.of(1, false, false, "VALIDATION"),
                Arguments.of(3, false, false, "NOT_FOUND"),
                Arguments.of(2, true, false, "BLOCKED"),
                Arguments.of(2, false, true, "BLOCKED"));
    }

    private static final class FakeRequests extends FriendRequestDao {
        private RequestStatus status;
        private final boolean receiverBlocksSender;
        private final boolean senderBlocksReceiver;
        private boolean friends;
        private FriendRelationship relationship = FriendRelationship.NONE;

        private FakeRequests(RequestStatus status, boolean receiverBlocksSender, boolean senderBlocksReceiver) {
            this.status = status;
            this.receiverBlocksSender = receiverBlocksSender;
            this.senderBlocksReceiver = senderBlocksReceiver;
        }

        @Override public long senderForReceiver(Connection connection, long id, long receiver) {
            return id == 42 && receiver == 2 ? 1 : 0;
        }

        @Override public boolean lockActiveUsers(Connection connection, long first, long second) {
            return (first == 1 && second == 2) || (first == 2 && second == 1);
        }

        @Override public boolean isBlocked(Connection connection, long first, long second) {
            return receiverBlocksSender || senderBlocksReceiver;
        }

        @Override public FriendRelationship relationship(Connection connection, long actor, long other) {
            return relationship;
        }

        @Override public boolean respond(Connection connection, long requestId, long receiver, RequestStatus next) {
            if (status != RequestStatus.PENDING || senderForReceiver(connection, requestId, receiver) == 0) return false;
            status = next;
            return true;
        }

        @Override public void insertFriendship(Connection connection, long first, long second) {
            assertTrue(lockActiveUsers(connection, first, second));
            friends = true;
        }

        @Override public boolean deleteFriendship(Connection connection, long first, long second) {
            if (!lockActiveUsers(connection, first, second) || !friends) return false;
            friends = false;
            return true;
        }
    }
}
