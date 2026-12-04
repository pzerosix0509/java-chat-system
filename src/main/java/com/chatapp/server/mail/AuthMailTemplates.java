package com.chatapp.server.mail;

public final class AuthMailTemplates {
    private AuthMailTemplates() {}

    public static MailGateway.Result sendOtp(MailGateway mail, String recipient, String otp) {
        return mail.send(recipient, "MyBrand — Mã xác minh",
            "Mã xác minh của bạn: " + otp + "\nMã có hiệu lực trong 5 phút.");
    }

    public static MailGateway.Result sendPassword(MailGateway mail, String recipient, String password) {
        return mail.send(recipient, "MyBrand — Mật khẩu mới",
            "Mật khẩu mới của bạn: " + password + "\nBạn có thể đổi mật khẩu sau khi đăng nhập.");
    }
}
