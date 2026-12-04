package com.cyanbukkit.observer.recording;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Only decoded server fields; does not claim full hidden world or applied client state. */
public final class ServerProjection {
    private final Map<String, Object> known = new LinkedHashMap<>();
    public synchronized Map<String, Object> accept(String packetId, Map<String, Object> fields) {
        Map<String, Object> updates = new LinkedHashMap<>();
        if (fields.containsKey("stack") && fields.containsKey("slot"))
            updates.put("slot:" + fields.get("sync_id") + ":" + fields.get("slot"), fields.get("stack"));
        if (fields.containsKey("stacks")) updates.put("inventory:" + fields.get("sync_id"), fields.get("stacks"));
        if (fields.containsKey("screen_type")) {
            updates.put("menu_sync", fields.get("sync_id")); updates.put("menu_type", fields.get("screen_type"));
        }
        if (packetId.equals("minecraft:container_close")) updates.put("menu_open", false);
        if (fields.containsKey("screen_type")) updates.put("menu_open", true);
        for (String key : new String[]{"health", "food", "saturation", "experience_level", "experience_progress", "experience_total", "score_value", "cooldown_ticks"})
            if (fields.containsKey(key)) updates.put(key, fields.get(key));
        if (fields.containsKey("entity_id") && fields.containsKey("equipment_slots"))
            updates.put("entity_equipment:" + fields.get("entity_id"), fields.get("equipment_slots"));
        if (fields.containsKey("block_pos")) updates.put("block:" + fields.get("block_pos"), fields.get("block"));
        if (fields.containsKey("entity_id") && fields.containsKey("entity_type"))
            updates.put("visible_entity:" + fields.get("entity_id"), fields.get("entity_type"));
        if (fields.containsKey("removed_from_client_view")) updates.put("entities_visibility_lost", fields.get("removed_from_client_view"));
        if (fields.containsKey("chunk_unloaded")) updates.put("chunk_visibility_lost", fields.get("chunk_unloaded"));
        if (fields.containsKey("display_slot"))
            updates.put("scoreboard_display:" + fields.get("display_slot"),
                    Boolean.TRUE.equals(fields.get("objective_cleared")) ? "cleared" : "shown");
        if (fields.containsKey("objective_mode")) updates.put("scoreboard_objective_mode", fields.get("objective_mode"));
        if (Boolean.TRUE.equals(fields.get("score_reset"))) updates.put("scoreboard_score_reset", true);
        Map<String, Object> changes = new LinkedHashMap<>();
        updates.forEach((key, value) -> {
            if (!known.containsKey(key) || !Objects.equals(known.get(key), value)) {
                Map<String, Object> diff = new LinkedHashMap<>();
                diff.put("before", known.get(key)); diff.put("after", value); changes.put(key, diff);
                known.put(key, value);
            }
        });
        // Unbounded exploration must not retain the entire world in memory.
        if (known.size() > 4096) known.clear();
        return changes;
    }
    public synchronized void reset() { known.clear(); }
}
