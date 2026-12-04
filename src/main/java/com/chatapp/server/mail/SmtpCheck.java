package com.chatapp.server.mail;

import com.chatapp.common.config.ConfigLoader;

public final class SmtpCheck {
    private SmtpCheck() {}

    public static void main(String[] args) {
        if (args.length != 1) throw new IllegalArgumentException("Supply one test recipient");
        var mail = new SmtpMailGateway(ConfigLoader.load().smtp());
        var result = mail.send(args[0], "ChatApp — Kiểm tra SMTP", "Thư thử từ Java server.");
        System.out.println("SMTP submission: " + result);
        if (result != MailGateway.Result.ACCEPTED) System.exit(1);
    }
}
