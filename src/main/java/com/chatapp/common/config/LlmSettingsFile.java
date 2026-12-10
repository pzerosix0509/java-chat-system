package com.chatapp.common.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/** Edits the server's external properties while retaining its other settings. */
final class LlmSettingsFile {
    private final Path path;

    LlmSettingsFile(Path path) throws IOException {
        this.path = path.toRealPath();
    }

    Properties read() throws IOException {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(path)) {
            properties.load(reader);
        }
        return properties;
    }

    void save(boolean enabled, String provider, String endpoint, String model, String timeout,
              String newKey, boolean removeKey, String environmentKey) throws IOException {
        var properties = read();
        String oldEndpoint = properties.getProperty("llm.api.base.url", "").strip();
        String oldKey = properties.getProperty("llm.api.key", "");
        if (!oldEndpoint.equals(endpoint.strip()) && !oldKey.isBlank()
                && !removeKey && (newKey.isBlank() || environmentKey != null)) {
            throw new ConfigurationException("Khi đổi URL, hãy nhập API key cho URL mới hoặc xóa key đã lưu.");
        }
        if (newKey.strip().chars().anyMatch(character -> character <= 32 || character >= 127)) {
            throw new ConfigurationException("API key chứa ký tự không hợp lệ.");
        }
        properties.setProperty("llm.enabled", Boolean.toString(enabled));
        properties.setProperty("llm.provider", provider.strip());
        properties.setProperty("llm.api.base.url", endpoint.strip());
        properties.setProperty("llm.model", model.strip());
        properties.setProperty("llm.timeout.seconds", timeout.strip());
        if (removeKey) properties.remove("llm.api.key");
        if (!removeKey && !newKey.isBlank() && environmentKey == null) {
            properties.setProperty("llm.api.key", newKey.strip());
        }

        var effective = new Properties();
        effective.putAll(properties);
        if (environmentKey != null) effective.setProperty("llm.api.key", environmentKey);
        AppConfig.readLlm(effective);

        // On POSIX, createTempFile restricts access to the current account.
        Path temporary = Files.createTempFile(path.getParent(), ".llm-settings-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temporary)) {
                properties.store(writer, "Chat server configuration");
            }
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
