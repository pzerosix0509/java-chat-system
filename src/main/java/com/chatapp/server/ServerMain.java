package com.chatapp.server;

import com.chatapp.common.config.AppConfig;
import com.chatapp.common.config.ConfigLoader;
import com.chatapp.common.security.PasswordHasher;
import com.chatapp.common.util.DbUtil;
import com.chatapp.server.mail.SmtpMailGateway;
import java.time.Clock;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Starts the CORE-02 TCP listener on the configured endpoint. */
public final class ServerMain {
    private static final Logger LOG = LoggerFactory.getLogger(ServerMain.class);

    private ServerMain() {
    }

    public static void main(String[] args) throws IOException {
        AppConfig config = ConfigLoader.load();
        config.validateServer();
        var smtp = config.smtp();
        var passwords = new PasswordHasher(config.passwordAlgorithm());
        String otpSecret = smtp.enabled() ? config.resetOtpSecret() : null;
        try (var database = new DbUtil(config.database());
             var resets = new PasswordResetHandler(database, passwords, new SmtpMailGateway(smtp), Clock.systemUTC(), otpSecret);
             ServerSocket listener = new ServerSocket()) {
            var router = new MessageRouter();
            var accountAuth = new AccountAuthService(database, passwords);

            var sessions = accountAuth.registerHandlers(router,
                java.time.Duration.ofSeconds(config.server().presenceTimeoutSeconds()), java.time.Clock.systemUTC());
            var friendships = new FriendshipService(database);

            new SearchHandler(accountAuth, new SearchService(database)).registerHandlers(router);
            new BlockHandler(accountAuth, new BlockService(database), sessions).registerHandlers(router);
            new FriendshipHandler(accountAuth, friendships, sessions).registerHandlers(router);
            new UserProfileHandler(accountAuth, database, friendships).registerHandlers(router);
            new SpamReportHandler(accountAuth, new SpamReportService(database)).registerHandlers(router);
            new LlmHandler(accountAuth, new LlmService(database, config.llm())).registerHandlers(router);
            var chat = new ChatService(database);
            new GroupHandler(accountAuth, new GroupService(database), sessions).registerHandlers(router);
            new DirectMessageHandler(chat, sessions).registerHandlers(router);
            new GroupMessageHandler(chat, sessions).registerHandlers(router);
            new GroupKeyHandler(new GroupKeyService(database), sessions).registerHandlers(router);
            resets.registerHandlers(router);
            listener.bind(new InetSocketAddress(config.server().host(), config.server().port()));
            LOG.info("TCP server listening on {}", listener.getLocalSocketAddress());
            try (var server = new ChatServer(listener, router)) {
                Thread hook = new Thread(() -> {
                    try { server.close(); } catch (IOException ex) { LOG.warn("Socket shutdown failed", ex); }
                }, "chat-server-shutdown");
                Runtime.getRuntime().addShutdownHook(hook);
                try {
                    server.serve();
                } finally {
                    try { Runtime.getRuntime().removeShutdownHook(hook); }
                    catch (IllegalStateException ignored) { /* JVM shutdown already started. */ }
                }
            }
        }
    }
}
