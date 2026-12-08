package com.chatapp.admin.dto;

import java.time.LocalDateTime;

public record SpamReportRow(long id, LocalDateTime createdAt, Party reporter, Party accused,
                            String reason, Status status, Detail detail) {
    public enum Status {
        OPEN("Chưa xử lý", "spam-status-pending"),
        REVIEWED("Đang xem xét", "spam-status-reviewing"),
        ACTIONED("Đã xử lý · Khóa", "spam-status-resolved"),
        DISMISSED("Đã xử lý · Không khóa", "spam-status-resolved");

        private final String label;
        private final String style;
        Status(String label, String style) {
            this.label = label;
            this.style = style;
        }
        public String getLabel() { return label; }
        public String style() { return style; }
        public boolean pending() { return this == OPEN || this == REVIEWED; }
    }

    public record Party(String username, String fullName) {
        public String getUsername() { return username; }
        public String getFullName() { return fullName; }
        public String getInitials() {
            return username.isBlank() ? "?" : new String(Character.toChars(username.codePointAt(0)))
                .toUpperCase(java.util.Locale.ROOT);
        }
    }

    public record Detail(String description, String reviewer, LocalDateTime reviewedAt,
                         String accountStatus, LocalDateTime lockedUntil, Long messageId,
                         LocalDateTime messageTime, String conversationType, boolean encrypted, boolean deleted) {}

    public LocalDateTime getCreatedAt() { return createdAt; }
    public Party getReporter() { return reporter; }
    public Party getAccused() { return accused; }
    public String getReasonSummary() { return reason; }
    public Status getStatus() { return status; }
}
