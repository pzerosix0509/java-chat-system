package com.chatapp.common.config;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LlmSettingsFileTest {
    private static final String ENDPOINT = "https://example.test/v1";

    @TempDir Path directory;

    @Test void savesSettingsForServerAndNeverPersistsEnvironmentKey() throws Exception {
        Path path = directory.resolve("server.local.properties");
        Files.writeString(path, "server.port=12345\ndb.password=previous-value\n");
        var editor = new LlmSettingsFile(path);
        editor.save(true, "compatible", ENDPOINT, "model", "5", "", false, "environment-key");
        String saved = Files.readString(path);
        assertFalse(saved.contains("environment-key"));
        var config = ConfigLoader.load(directory, path.toString(), Map.of("CHATAPP_LLM_API_KEY", "environment-key"));
        assertEquals(12345, config.server().port());
        assertEquals("previous-value", editor.read().getProperty("db.password"));
        assertEquals("environment-key", config.llm().apiKey());
        assertEquals(ENDPOINT, config.llm().endpoint());
        assertEquals(5, config.llm().timeoutSeconds());
        var openAi = ConfigLoader.load(directory, path.toString(), Map.of(
                "OPENAI_API_KEY", "provider-key", "OPENAI_API_URL", "https://provider.test/v1"));
        assertEquals("provider-key", openAi.llm().apiKey());
        assertEquals("https://provider.test/v1", openAi.llm().endpoint());
        assertEquals("server-key", ConfigLoader.llmKeyFromEnvironment(Map.of(
                "OPENAI_API_KEY", "provider-key", "CHATAPP_LLM_API_KEY", "server-key")));
    }

    @Test void validatesBeforeSavingAndRetainsOrRemovesExistingKey() throws Exception {
        Path path = directory.resolve("server.local.properties");
        Files.createFile(path);
        var editor = new LlmSettingsFile(path);
        editor.save(true, "compatible", ENDPOINT, "model", "5", "stored-key", false, null);
        editor.save(true, "compatible", ENDPOINT, "new-model", "5", "", false, null);
        assertEquals("stored-key", editor.read().getProperty("llm.api.key"));
        String before = Files.readString(path);
        assertThrows(ConfigurationException.class,
                () -> editor.save(true, "compatible", "https://different.test/v1", "model", "5", "", false, null));
        assertThrows(ConfigurationException.class,
                () -> editor.save(true, "compatible", ENDPOINT, "model", "301", "", false, null));
        assertThrows(ConfigurationException.class,
                () -> editor.save(true, "compatible", ENDPOINT, "model", "5", "", true, null));
        assertEquals(before, Files.readString(path));
        editor.save(false, "compatible", ENDPOINT, "model", "5", "", true, null);
        assertNull(editor.read().getProperty("llm.api.key"));
    }
}
