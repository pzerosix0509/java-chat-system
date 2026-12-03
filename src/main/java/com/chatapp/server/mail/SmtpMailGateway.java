package com.chatapp.server.mail;

import com.chatapp.common.config.AppConfig;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SmtpMailGateway implements MailGateway {
    private static final Logger LOG = LoggerFactory.getLogger(SmtpMailGateway.class);
    private final AppConfig.Smtp config;
    private final Session session;

    public SmtpMailGateway(AppConfig.Smtp config) {
        this.config = config;
        var properties = new Properties();
        properties.setProperty("mail.smtp.auth", Boolean.toString(config.authentication()));
        properties.setProperty("mail.smtp.starttls.enable", Boolean.toString(config.startTls()));
        properties.setProperty("mail.smtp.starttls.required", Boolean.toString(config.startTls()));
        properties.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        for (String setting : new String[] {"connectiontimeout", "timeout", "writetimeout"}) {
            properties.setProperty("mail.smtp." + setting, Integer.toString(config.timeoutMillis()));
        }
        session = Session.getInstance(properties);
    }

    @Override public Result send(String recipient, String subject, String body) {
        if (!config.enabled()) return Result.REJECTED;
        Transport connection = null;
        boolean sending = false;
        try {
            var message = createMessage(recipient, subject, body);
            connection = session.getTransport("smtp");
            connection.connect(config.host(), config.port(),
                config.authentication() ? config.username() : null,
                config.authentication() ? config.password() : null);
            sending = true;
            connection.sendMessage(message, message.getAllRecipients());
            return Result.ACCEPTED;
        } catch (SMTPSendFailedException failure) {
            LOG.warn("SMTP delivery failed with status {}", failure.getReturnCode());
            return failure.getReturnCode() >= 400 ? Result.REJECTED : Result.UNKNOWN;
        } catch (AuthenticationFailedException | SendFailedException rejected) {
            LOG.warn("SMTP rejected authentication or delivery");
            return Result.REJECTED;
        } catch (MessagingException failure) {
            LOG.warn("SMTP operation failed in phase {}", sending ? "delivery" : "setup");
            return sending ? Result.UNKNOWN : Result.REJECTED;
        } finally {
            if (connection != null) {
                try {
                    connection.close();
                } catch (MessagingException failure) {
                    LOG.debug("SMTP connection close failed");
                }
            }
        }
    }

    private MimeMessage createMessage(String recipient, String subject, String body) throws MessagingException {
        var message = new MimeMessage(session);
        message.setFrom(new InternetAddress(config.from(), true));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(recipient, true));
        message.setSubject(subject, StandardCharsets.UTF_8.name());
        message.setText(body, StandardCharsets.UTF_8.name());
        message.saveChanges();
        return message;
    }
}
