package com.chatapp.server.mail;

@FunctionalInterface
public interface MailGateway {
    enum Result { ACCEPTED, REJECTED, UNKNOWN }

    Result send(String recipient, String subject, String body);
}
