package lab.target;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TruthLogTest {
    @TempDir Path directory;
    @Test void serverTruthHasTicksBranchesAndPseudonymsNotRawIdentity() throws Exception {
        Path output = directory.resolve("truth/target.jsonl"); UUID uuid = UUID.randomUUID();
        String first;
        try (TruthLog log = new TruthLog(output)) {
            first = log.anonymous(uuid); assertEquals(first, log.anonymous(uuid)); assertEquals(20, first.length());
            log.event(42, "handler_branch", first, "queue\"branch\nnext");
        }
        String jsonl = Files.readString(output);
        assertFalse(jsonl.contains(uuid.toString())); assertTrue(jsonl.contains("\"tick\":42"));
        assertTrue(jsonl.contains("\"monotonic_ns\":")); assertTrue(jsonl.contains("instrumented_server"));
        assertTrue(jsonl.contains("queue\\\"branch\\nnext")); assertEquals(1, jsonl.lines().count());
        try (TruthLog nextRun = new TruthLog(directory.resolve("next.jsonl"))) { assertNotEquals(first, nextRun.anonymous(uuid)); }
    }
}
