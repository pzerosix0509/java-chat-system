package com.chatapp.user.util;

public final class NumberUtil {

    // Prevent instantiation of utility class
    private NumberUtil() {
        throw new UnsupportedOperationException("Utility class");
    }

    public static boolean isPositiveInteger(String str) {
        if (str == null || str.isEmpty()) {
            return false;
        }
        int length = str.length();
        for (int i = 0; i < length; i++) {
            char c = str.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}
