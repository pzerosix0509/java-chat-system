package com.chatapp.user.auth;

import java.util.Optional;
import java.util.regex.Pattern;
import com.chatapp.common.dto.ProfileUpdate;
import java.time.LocalDate;
import java.util.Set;

/** Pure validation shared by the login/register presenters and their tests. */
public final class AuthValidation {

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_]{3,50}");
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    private AuthValidation() {
    }

    public static boolean validEmail(String email) {
        return email != null && email.length() <= 254 && email.indexOf(0) < 0 && EMAIL.matcher(email).matches();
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
        var passwordProblem = validateNewPassword(password);
        if (passwordProblem.isPresent()) return passwordProblem;
        if (!password.equals(confirmPassword)) {
            return Optional.of("Mật khẩu xác nhận không khớp.");
        }
        return Optional.empty();
    }

    public static Optional<String> validateNewPassword(String password) {
        if (password == null || password.length() < 8) {
            return Optional.of("Mật khẩu phải có ít nhất 8 ký tự.");
        }
        return Optional.empty();
    }

    public static Optional<String> validatePasswordChange(
            String currentPassword, String newPassword, String confirmation
    ) {
        if (currentPassword == null || currentPassword.isEmpty()) {
            return Optional.of("Vui lòng nhập mật khẩu hiện tại.");
        }
        var problem = validateNewPassword(newPassword);
        if (problem.isPresent()) return problem;
        if (currentPassword.equals(newPassword)) {
            return Optional.of("Mật khẩu mới phải khác mật khẩu hiện tại.");
        }
        if (!newPassword.equals(confirmation)) {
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

    private static final Set<String> PROFILE_GENDERS = Set.of(
        "MALE", "FEMALE", "OTHER", "PREFER_NOT_TO_SAY"
    );

    public static Optional<String> validateProfileUpdate(
            ProfileUpdate update,
            LocalDate today
    ) {
        if (update.fullName().length() < 2 || update.fullName().length() > 150) {
            return Optional.of("Họ tên phải có từ 2 đến 150 ký tự.");
        }

        if (update.address() != null && update.address().length() > 255) {
            return Optional.of("Địa chỉ không được vượt quá 255 ký tự.");
        }

        if (update.birthDate() != null && update.birthDate().isAfter(today)) {
            return Optional.of("Ngày sinh không được nằm trong tương lai.");
        }

        if (update.gender() == null || !PROFILE_GENDERS.contains(update.gender())) {
            return Optional.of("Vui lòng chọn giới tính hợp lệ.");
        }

        if (update.email().length() > 254
                || !EMAIL.matcher(update.email()).matches()) {
            return Optional.of("Địa chỉ thư điện tử không hợp lệ.");
        }

        return Optional.empty();
    }
}
