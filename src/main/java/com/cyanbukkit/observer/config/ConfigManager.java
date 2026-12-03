package com.cyanbukkit.observer.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

/** Pure Java persistence. The Fabric entrypoint supplies FabricLoader.getConfigDir(). */
public final class ConfigManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long MAX_FILE_BYTES = 16 * 1024;
    private static Path file;
    private static ObserverConfig current = new ObserverConfig();
    private static String loadWarning = "";

    private ConfigManager() { }

    public static synchronized void initialize(Path configDirectory) {
        Path requested = configDirectory.toAbsolutePath().normalize().resolve("labs-plugin-observer.json");
        if (requested.equals(file)) return;
        file = requested;
        current = new ObserverConfig();
        loadWarning = "";
        if (!Files.exists(file)) return;
        try {
            if (Files.isSymbolicLink(file) || Files.size(file) > MAX_FILE_BYTES) throw new IOException();
            String json;
            try (var input = Files.newInputStream(file)) {
                byte[] bytes = input.readNBytes((int) MAX_FILE_BYTES + 1);
                if (bytes.length > MAX_FILE_BYTES) throw new IOException();
                json = new String(bytes, StandardCharsets.UTF_8);
            }
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
            ObserverConfig loaded = GSON.fromJson(object, ObserverConfig.class);
            if (!loaded.persistApiKey) loaded.apiKey = "";
            loaded.validate();
            ApiEndpoint.normalize(loaded.baseUrl, loaded.allowLocalhostHttp, loaded.allowHttp);
            current = loaded;
        } catch (IOException | RuntimeException e) {
            // Do not log parse errors: Gson errors can contain secret values.
            loadWarning = "配置文件无法安全读取，已使用默认设置；原文件未修改。";
        }
    }

    public static synchronized ObserverConfig get() { return current.copy(); }
    public static synchronized String loadWarning() { return loadWarning; }
    public static synchronized Path path() { return file; }

    public static synchronized void save(ObserverConfig settings) throws IOException {
        if (file == null) throw new IOException("配置目录尚未初始化。");
        ObserverConfig checked = settings.copy();
        checked.validate();
        ApiEndpoint.normalize(checked.baseUrl, checked.allowLocalhostHttp, checked.allowHttp);
        ObserverConfig disk = checked.copy();
        if (!disk.persistApiKey) disk.apiKey = "";
        Path temporary = null;
        try {
            Files.createDirectories(file.getParent());
            if (Files.isSymbolicLink(file)) throw new IOException();
            temporary = Files.createTempFile(file.getParent(), ".observer-settings-", ".tmp");
            restrictPermissions(temporary);
            Files.writeString(temporary, GSON.toJson(disk), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            current = checked; // Retain an explicitly entered key only in memory when persistence is off.
            loadWarning = "";
        } catch (IOException | SecurityException e) {
            throw new IOException("无法保存配置，请检查本地配置目录的权限。");
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
            }
        }
    }

    private static void restrictPermissions(Path path) throws IOException {
        try {
            Files.setPosixFilePermissions(path, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException ignored) {
            // Windows inherits the user's directory ACL. Opt-in UI warns that the key is plain text.
        }
    }
}
