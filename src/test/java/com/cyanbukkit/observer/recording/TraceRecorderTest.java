package com.cyanbukkit.observer.recording;

import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TraceRecorderTest {
    @TempDir Path directory;
    @Test void writesValidJsonAndDrainsOnClose() throws Exception {
        var recorder = new TraceRecorder(directory, 32);
        recorder.record("marker", Map.of("label", "quote\"\\newline\n"));
        recorder.close();
        var lines = Files.readAllLines(recorder.path());
        assertEquals(3, lines.size());
        assertEquals("session_start", JsonParser.parseString(lines.getFirst()).getAsJsonObject().get("kind").getAsString());
        assertEquals("quote\"\\newline\n", JsonParser.parseString(lines.get(1)).getAsJsonObject().getAsJsonObject("fields").get("label").getAsString());
        assertEquals("session_end", JsonParser.parseString(lines.getLast()).getAsJsonObject().get("kind").getAsString());
        assertNull(recorder.failure());
    }
    @Test void stoppedRecorderRejectsNewRecords() throws Exception {
        var recorder = new TraceRecorder(directory, 8);
        recorder.close();
        assertFalse(recorder.record("late", Map.of()));
        recorder.close();
    }
    @Test void multipleProducersHaveStrictlyIncreasingSequences() throws Exception {
        var recorder = new TraceRecorder(directory, 8192);
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int i = 0; i < 4; i++) pool.submit(() -> {
                for (int j = 0; j < 500; j++) recorder.record("packet", Map.of("index", j));
            });
        }
        recorder.close();
        long previous = 0;
        var lines = Files.readAllLines(recorder.path());
        for (String line : lines.subList(0, lines.size() - 1)) {
            long sequence = JsonParser.parseString(line).getAsJsonObject().get("seq").getAsLong();
            assertTrue(sequence > previous); previous = sequence;
        }
        assertEquals(0, recorder.dropped());
        assertEquals(2002, lines.size());
    }
    @Test void queueOverflowIsCountedAndDoesNotBlock() throws Exception {
        var recorder = new TraceRecorder(directory, 1);
        int rejected = 0;
        for (int i = 0; i < 10_000; i++) if (!recorder.record("packet", Map.of("i", i))) rejected++;
        recorder.close();
        assertEquals(rejected, recorder.dropped());
        assertEquals(rejected, JsonParser.parseString(Files.readAllLines(recorder.path()).getLast())
                .getAsJsonObject().get("dropped").getAsInt());
    }
}
