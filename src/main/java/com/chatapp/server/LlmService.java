package com.chatapp.server;

import com.chatapp.common.config.AppConfig;
import com.chatapp.common.util.DbUtil;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Runs LLM assist requests and records usage metadata (no message content). */
public final class LlmService {
    private static final Logger LOG = LoggerFactory.getLogger(LlmService.class);
    private final DbUtil database;
    private final AppConfig.Llm config;
    private final LlmClient client;

    public LlmService(DbUtil database, AppConfig.Llm config) {
        this(database, config, new LlmClient(config));
    }

    LlmService(DbUtil database, AppConfig.Llm config, LlmClient client) {
        this.database = Objects.requireNonNull(database, "database");
        this.config = Objects.requireNonNull(config, "config");
        this.client = Objects.requireNonNull(client, "client");
    }

    public LlmClient.Result assist(long userId, String mode, String text) throws Exception {
        String feature = mode.toUpperCase(java.util.Locale.ROOT);
        if (!"REWRITE".equals(feature) && !"SUGGEST_REPLY".equals(feature)) {
            throw new IllegalArgumentException("Unsupported LLM mode.");
        }
        try {
            LlmClient.Result result = client.complete(feature, text);
            log(userId, feature, "SUCCESS", result.inputTokens(), result.outputTokens(), null);
            return result;
        } catch (Exception failure) {
            logSafe(userId, feature, "FAILED", null, null, safeError(failure));
            throw failure;
        }
    }

    public LlmClient.Suggestions suggest(long userId, JsonNode context, String input) throws Exception {
        try {
            var result = client.suggest(context, input);
            log(userId, "SUGGEST_REPLY", "SUCCESS", result.inputTokens(), result.outputTokens(), null);
            return result;
        } catch (Exception failure) {
            logSafe(userId, "SUGGEST_REPLY", "FAILED", null, null, safeError(failure));
            throw failure;
        }
    }

    private void logSafe(long userId, String feature, String status, Integer in, Integer out, String error) {
        try { log(userId, feature, status, in, out, error); }
        catch (Exception e) { LOG.warn("Could not record llm usage: {}", e.getClass().getSimpleName()); }
    }

    private void log(long userId, String feature, String status, Integer in, Integer out, String error) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement st = connection.prepareStatement("""
                     INSERT INTO llm_usage_logs (user_id, conversation_id, source_message_id, feature, provider, model_name, input_tokens, output_tokens, status, error_message)
                     VALUES (?, NULL, NULL, ?, ?, ?, ?, ?, ?, ?)
                     """)) {
            st.setLong(1, userId);
            st.setString(2, feature);
            st.setString(3, config.provider());
            st.setString(4, config.model());
            if (in == null) st.setNull(5, Types.INTEGER); else st.setInt(5, in);
            if (out == null) st.setNull(6, Types.INTEGER); else st.setInt(6, out);
            st.setString(7, status);
            if (error == null) st.setNull(8, Types.VARCHAR); else st.setString(8, error);
            st.executeUpdate();
        }
    }

    static String safeError(Exception failure) {
        // Provider/parser diagnostics can contain prompts, credentials or response bodies.
        if (failure instanceof LlmClient.ProviderFailure provider) return provider.code();
        return failure.getClass().getSimpleName();
    }
}
