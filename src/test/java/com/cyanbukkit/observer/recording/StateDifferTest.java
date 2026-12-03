package com.cyanbukkit.observer.recording;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StateDifferTest {
    @Test void initialValueIsUnknownNotZero() {
        var differ = new StateDiffer();
        var change = (Map<?, ?>) differ.update(Map.of("health", 20)).get("health");
        assertNull(change.get("before"));
        assertEquals(20, change.get("after"));
    }
    @Test void unchangedSnapshotDoesNotEmit() {
        var differ = new StateDiffer();
        differ.update(Map.of("health", 20));
        assertTrue(differ.update(Map.of("health", 20)).isEmpty());
    }
    @Test void changeRetainsBeforeAndAfter() {
        var differ = new StateDiffer();
        differ.update(Map.of("health", 20));
        assertEquals(Map.of("before", 20, "after", 19), differ.update(Map.of("health", 19)).get("health"));
    }
    @Test void resetAndMissingValuesBecomeUnknown() {
        var differ = new StateDiffer();
        differ.update(Map.of("health", 20));
        differ.update(Map.of());
        assertNull(((Map<?, ?>) differ.update(Map.of("health", 10)).get("health")).get("before"));
        differ.reset();
        assertNull(((Map<?, ?>) differ.update(Map.of("health", 10)).get("health")).get("before"));
    }
}
