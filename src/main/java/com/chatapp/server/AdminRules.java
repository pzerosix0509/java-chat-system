package com.chatapp.server;

final class AdminRules {
    private AdminRules() {}

    static boolean permitsAction(String status, String action) {
        return switch (action) {
            case "LOCK_USER" -> "ACTIVE".equals(status);
            case "UNLOCK_USER" -> "LOCKED".equals(status);
            case "UPDATE_USER", "DELETE_USER", "RESET_PASSWORD" ->
                "ACTIVE".equals(status) || "LOCKED".equals(status);
            default -> false;
        };
    }

    static String userOrder(String sortBy, String direction) {
        String column = switch (sortBy) {
            case "CREATED" -> "u.created_at";
            case "NAME" -> "lower(full_name)";
            default -> throw new IllegalArgumentException("Unknown user sort field");
        };
        return switch (direction) {
            case "" -> "user_id";
            case "ASC", "DESC" -> column + " " + direction + ",user_id";
            default -> throw new IllegalArgumentException("Unknown user sort direction");
        };
    }
}
