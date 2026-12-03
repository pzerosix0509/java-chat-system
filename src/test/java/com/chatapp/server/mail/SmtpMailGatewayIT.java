package com.chatapp.server.mail;

import com.chatapp.common.config.AppConfig;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SmtpMailGatewayIT {
    @Test void acceptedRejectedTimeoutAndUnavailable() throws Exception {
        assertEquals(MailGateway.Result.ACCEPTED, submit(250, false));
        assertEquals(MailGateway.Result.REJECTED, submit(451, false));
        assertEquals(MailGateway.Result.UNKNOWN, submit(0, false));
        assertEquals(MailGateway.Result.REJECTED, submit(535, true));

        int port;
        try (var listener = listener()) { port = listener.getLocalPort(); }
        assertEquals(MailGateway.Result.REJECTED, send(port, false));
    }

    private static MailGateway.Result submit(int reply, boolean auth) throws Exception {
        try (var listener = listener()) {
            var fixture = CompletableFuture.runAsync(() -> exchange(listener, reply));
            var result = send(listener.getLocalPort(), auth);
            fixture.get(4, TimeUnit.SECONDS);
            return result;
        }
    }

    private static ServerSocket listener() throws Exception {
        return new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
    }

    private static MailGateway.Result send(int port, boolean auth) {
        var config = new AppConfig.Smtp(true, "127.0.0.1", port, "test", "fixture-secret",
            auth, false, "sender@example.test", 450);
        return new SmtpMailGateway(config).send("receiver@example.test", "Xác minh", "Mã thử: 028451");
    }

    private static void exchange(ServerSocket listener, int reply) {
        try (var socket = listener.accept();
             var input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
             var out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.US_ASCII)) {
            socket.setSoTimeout(3000);
            out.print("220 localhost SMTP\r\n");
            out.flush();
            boolean data = false;
            StringBuilder message = new StringBuilder();
            for (String command; (command = input.readLine()) != null;) {
                if (data && !command.equals(".")) {
                    message.append(command).append('\n');
                    continue;
                }
                if (data) {
                    data = false;
                    assertTrue(message.toString().contains("028451"));
                    assertTrue(message.toString().contains("receiver@example.test"));
                    if (reply == 0) {
                        Thread.sleep(650);
                        return;
                    }
                    out.print(reply + " Delivery response\r\n");
                } else if (command.startsWith("EHLO")) out.print("250-localhost\r\n250 AUTH PLAIN\r\n");
                else if (command.startsWith("AUTH")) out.print("535 Authentication failed\r\n");
                else if (command.equals("DATA")) {
                    data = true;
                    out.print("354 Send data\r\n");
                } else if (command.equals("QUIT")) {
                    out.print("221 Bye\r\n");
                    out.flush();
                    return;
                } else out.print("250 OK\r\n");
                out.flush();
            }
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }
}
