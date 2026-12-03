package com.cyanbukkit.observer.recording;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded local JSONL writer; packet threads never perform disk I/O. */
public final class TraceRecorder implements AutoCloseable {
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    private final ArrayBlockingQueue<Map<String, Object>> queue;
    private final BufferedWriter writer;
    private final Thread worker;
    private final String session = UUID.randomUUID().toString();
    private final long started = System.nanoTime();
    private final AtomicLong dropped = new AtomicLong();
    private long sequence;
    private volatile boolean accepting = true;
    private volatile IOException failure;
    private final Path path;

    public TraceRecorder(Path directory, int capacity) throws IOException {
        queue = new ArrayBlockingQueue<>(capacity);
        Files.createDirectories(directory);
        path = directory.resolve(Instant.now().toString().replace(':', '-') + "-" + session + ".jsonl");
        writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8);
        worker = new Thread(this::writeLoop, "labs-observer-writer");
        worker.setDaemon(true);
        worker.start();
        record("session_start", Map.of("minecraft", "1.21.11", "schema", 3,
                "scope", "client_visible", "privacy", "raw_item_nbt_components_and_menu_text_local_only_not_ai;may_contain_item_profiles_and_plugin_metadata;chat_auth_packets_omitted"));
    }

    public synchronized boolean record(String kind, Map<String, ?> fields) {
        if (!accepting || failure != null) return false;
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("seq", ++sequence);
        row.put("session", session);
        row.put("elapsed_ns", System.nanoTime() - started);
        row.put("kind", kind);
        row.put("fields", new LinkedHashMap<>(fields));
        if (!queue.offer(row)) {
            dropped.incrementAndGet();
            return false;
        }
        return true;
    }

    private void writeLoop() {
        try {
            while (accepting || !queue.isEmpty()) {
                Map<String, Object> row = queue.poll(200, TimeUnit.MILLISECONDS);
                if (row != null) {
                    writer.write(GSON.toJson(row));
                    writer.newLine();
                } else writer.flush();
            }
            writer.write(GSON.toJson(Map.of("kind", "session_end", "session", session,
                    "dropped", dropped.get(), "elapsed_ns", System.nanoTime() - started)));
            writer.newLine();
        } catch (IOException e) {
            failure = e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = new IOException("Writer interrupted", e);
        } finally {
            try { writer.close(); } catch (IOException e) { failure = e; }
        }
    }

    public long elapsedNanos() { return System.nanoTime() - started; }
    public Path path() { return path; }
    public long dropped() { return dropped.get(); }
    public IOException failure() { return failure; }

    @Override
    public void close() throws IOException {
        synchronized (this) { accepting = false; }
        try {
            worker.join(10_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while draining trace", e);
        }
        if (worker.isAlive()) throw new IOException("Trace writer did not finish within 10 seconds");
        if (failure != null) throw failure;
    }
}
