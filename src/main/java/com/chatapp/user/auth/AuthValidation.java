package com.chatapp.user.auth;

import java.util.Optional;
import java.util.regex.Pattern;

/** Pure validation shared by the login/register presenters and their tests. */
public final class AuthValidation {

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_]{3,50}");
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    private AuthValidation() {
    }

    public static Optional<String> validateLogin(String identifier, String password) {
        if (blank(identifier)) {
            return Optional.of("Vui lòng nhập email hoặc tên đăng nhập.");
        }
        if (password == null || password.isEmpty()) {
            return Optional.of("Vui lòng nhập mật khẩu.");
        }
        return Optional.empty();
    }

    public static Optional<String> validateRegister(
        String fullName, String username, String email,
        String password, String confirmPassword
    ) {
        String name = trim(fullName);
        String login = trim(username);
        String mail = trim(email);

        if (name.length() < 2 || name.length() > 150) {
            return Optional.of("Họ tên phải có từ 2 đến 150 ký tự.");
        }
        if (!USERNAME.matcher(login).matches()) {
            return Optional.of("Tên đăng nhập dùng 3-50 ký tự: chữ, số hoặc dấu gạch dưới.");
        }
        if (mail.length() > 254 || !EMAIL.matcher(mail).matches()) {
            return Optional.of("Email không hợp lệ.");
        }
        if (password == null || password.length() < 8) {
            return Optional.of("Mật khẩu phải có ít nhất 8 ký tự.");
        }
        if (!password.equals(confirmPassword)) {
            return Optional.of("Mật khẩu xác nhận không khớp.");
        }
        return Optional.empty();
    }

    public static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static boolean blank(String value) {
        return trim(value).isEmpty();
    }
}
