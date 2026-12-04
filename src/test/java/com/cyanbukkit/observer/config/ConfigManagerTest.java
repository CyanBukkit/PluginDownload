package com.cyanbukkit.observer.config;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ConfigManagerTest {
    @TempDir Path directory;
    @Test void generationConcurrencyIsCopiedPersistedAndValidated() throws Exception {
        ConfigManager.initialize(directory);
        assertEquals(3, ConfigManager.get().generationMaxConcurrency);
        ObserverConfig config = ConfigManager.get(); config.generationMaxConcurrency = 6;
        ConfigManager.save(config);
        ConfigManager.initialize(directory.resolve("other")); ConfigManager.initialize(directory);
        assertEquals(6, ConfigManager.get().generationMaxConcurrency);
        for (int invalid : new int[]{-1, 0, 9}) {
            config.generationMaxConcurrency = invalid;
            assertThrows(IllegalArgumentException.class, config::validate);
        }
    }
    @Test void defaultsAreOffAndKeyIsMemoryOnlyUnlessExplicitlyOptedIn() throws Exception {
        ConfigManager.initialize(directory);
        assertFalse(ConfigManager.get().enabled);
        assertFalse(ConfigManager.get().consent);
        assertFalse(ConfigManager.get().persistApiKey);
        ObserverConfig draft = ConfigManager.get();
        draft.apiKey = "secret-config-key";
        draft.model = "test-model";
        ConfigManager.save(draft);
        assertEquals("secret-config-key", ConfigManager.get().apiKey);
        assertFalse(Files.readString(ConfigManager.path()).contains("secret-config-key"));
        // Force a reload by selecting a different directory, then returning.
        ConfigManager.initialize(directory.resolve("other"));
        ConfigManager.initialize(directory);
        assertEquals("", ConfigManager.get().apiKey);
        assertEquals("test-model", ConfigManager.get().model);
    }
    @Test void explicitPersistenceCanBeRevoked() throws Exception {
        ConfigManager.initialize(directory);
        ObserverConfig draft = ConfigManager.get();
        draft.apiKey = "secret-config-key";
        draft.persistApiKey = true;
        ConfigManager.save(draft);
        assertTrue(Files.readString(ConfigManager.path()).contains("secret-config-key"));
        ConfigManager.initialize(directory.resolve("other"));
        ConfigManager.initialize(directory);
        assertEquals("secret-config-key", ConfigManager.get().apiKey);
        draft = ConfigManager.get();
        draft.persistApiKey = false;
        ConfigManager.save(draft);
        assertFalse(Files.readString(ConfigManager.path()).contains("secret-config-key"));
    }
    @Test void returnsDefensiveCopyAndEnvironmentFallbackNeverLeaksThroughToString() {
        ConfigManager.initialize(directory);
        ObserverConfig snapshot = ConfigManager.get();
        snapshot.enabled = true;
        assertFalse(ConfigManager.get().enabled);
        assertEquals("environment-secret", snapshot.resolvedApiKey("environment-secret"));
        snapshot.apiKey = "explicit-secret";
        assertEquals("explicit-secret", snapshot.resolvedApiKey("environment-secret"));
        assertFalse(snapshot.toString().contains("explicit-secret"));
    }
    @Test void invalidConfigIsNotOverwrittenAndWarningHasNoSecret() throws Exception {
        Path file = directory.resolve("labs-plugin-observer.json");
        String bad = "{\"apiKey\":\"secret-malformed-key\", invalid";
        Files.writeString(file, bad);
        ConfigManager.initialize(directory);
        assertFalse(ConfigManager.get().enabled);
        assertFalse(ConfigManager.loadWarning().isBlank());
        assertFalse(ConfigManager.loadWarning().contains("secret-malformed-key"));
        assertEquals(bad, Files.readString(file));
    }
    @Test void validatesBoundedNumbersAndHeaderSafety() {
        ObserverConfig config = new ObserverConfig();
        config.temperature = Double.NaN;
        assertThrows(IllegalArgumentException.class, config::validate);
        config.temperature = .2;
        config.timeoutSeconds = 0;
        assertThrows(IllegalArgumentException.class, config::validate);
        config.timeoutSeconds = 45;
        config.apiKey = "key\r\nAuthorization: forged";
        var failure = assertThrows(IllegalArgumentException.class, config::validate);
        assertFalse(failure.getMessage().contains("forged"));
    }
}
