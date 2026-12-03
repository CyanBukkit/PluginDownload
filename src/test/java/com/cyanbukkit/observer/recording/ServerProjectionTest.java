package com.cyanbukkit.observer.recording;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ServerProjectionTest {
    @Test void decodedValuesStartUnknownAndDoNotRepeat() {
        var s = new ServerProjection();
        var changes = s.accept("minecraft:set_health", Map.of("health", 17));
        assertNull(((Map<?, ?>) changes.get("health")).get("before"));
        assertTrue(s.accept("minecraft:set_health", Map.of("health", 17)).isEmpty());
        assertEquals(Map.of("before", 17, "after", 20), s.accept("minecraft:set_health", Map.of("health", 20)).get("health"));
    }
    @Test void chunkAndEntityLossAreNotDeletion() {
        var s = new ServerProjection();
        assertTrue(s.accept("minecraft:forget_level_chunk", Map.of("chunk_unloaded", Map.of("x", 0, "z", 0))).containsKey("chunk_visibility_lost"));
        assertTrue(s.accept("minecraft:remove_entities", Map.of("removed_from_client_view", java.util.List.of(1))).containsKey("entities_visibility_lost"));
    }
    @Test void resetRestoresUnknown() {
        var s = new ServerProjection(); s.accept("minecraft:set_health", Map.of("health", 17)); s.reset();
        assertNull(((Map<?, ?>) s.accept("minecraft:set_health", Map.of("health", 17)).get("health")).get("before"));
    }
}
