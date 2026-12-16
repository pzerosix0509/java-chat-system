package com.chatapp.admin.dto;

import java.time.LocalDateTime;
import java.util.Objects;

public record ActivityStatRow(
    UserRow user,
    long appOpenCount,
    long peopleChattedCount,
    long groupsChattedCount,
    long activityCount,
    LocalDateTime lastActivityAt
) {
    public ActivityStatRow {
        Objects.requireNonNull(user, "user");
        Objects.requireNonNull(lastActivityAt, "lastActivityAt");
        if (appOpenCount < 0
            || peopleChattedCount < 0
            || groupsChattedCount < 0 || activityCount < 0) {
            throw new IllegalArgumentException(
                "Chỉ số hoạt động không được âm"
            );
        }
    }
}
