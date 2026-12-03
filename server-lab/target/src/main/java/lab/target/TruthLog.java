package lab.target;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Server-only output. No names, IPs, chat, credentials, UUIDs, or client trace input. */
final class TruthLog implements AutoCloseable {
    private final BufferedWriter writer;
    private final String run = UUID.randomUUID().toString();
    private final byte[] salt = new byte[32];
    private long sequence;
    TruthLog(Path path) throws IOException {
        new SecureRandom().nextBytes(salt);
        Files.createDirectories(path.toAbsolutePath().getParent());
        writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
    String anonymous(UUID uuid) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(salt);
            return HexFormat.of().formatHex(digest.digest(uuid.toString().getBytes(StandardCharsets.UTF_8))).substring(0, 20);
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    synchronized void event(long tick, String kind, String actor, String detail) {
        try {
            writer.write("{\"schema\":\"lab.server.truth.v1\",\"origin\":\"instrumented_server\",\"run\":" + quote(run)
                + ",\"seq\":" + ++sequence + ",\"tick\":" + tick + ",\"monotonic_ns\":" + System.nanoTime()
                + ",\"event\":" + quote(kind) + ",\"actor\":" + quote(actor) + ",\"detail\":" + quote(detail) + "}\n");
            writer.flush();
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }
    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }
    public void close() throws IOException { writer.close(); }
}
