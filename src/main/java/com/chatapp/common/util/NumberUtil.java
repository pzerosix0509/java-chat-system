package com.chatapp.common.util;

/** Utility methods for validating numeric text values. */
public final class NumberUtil {

    private NumberUtil() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns whether the supplied value contains one or more decimal digits.
     *
     * @param value text to validate
     * @return {@code true} when the value is non-null, non-empty, and numeric
     */
    public static boolean isPositiveInteger(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }

        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character < '0' || character > '9') {
                return false;
            }
        }

        return true;
    }
}
