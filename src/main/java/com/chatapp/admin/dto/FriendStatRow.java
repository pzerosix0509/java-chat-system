package com.chatapp.admin.dto;

import java.util.Objects;

public record FriendStatRow(
    UserRow user,
    long directFriends,
    long secondDegreeFriends,
    long totalConnections
) {
    public FriendStatRow {
        Objects.requireNonNull(user, "user");
        if (directFriends < 0 || secondDegreeFriends < 0 || totalConnections < directFriends
                || totalConnections - directFriends != secondDegreeFriends) {
            throw new IllegalArgumentException(
                "Số lượng bạn bè không nhất quán"
            );
        }
    }

}
