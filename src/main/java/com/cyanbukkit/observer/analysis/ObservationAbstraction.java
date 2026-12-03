package com.cyanbukkit.observer.analysis;

import com.google.gson.*;
import java.util.*;

/** Prediction-domain abstraction only; exported observed facts always retain exact sanitized values. */
public final class ObservationAbstraction {
    private ObservationAbstraction() {}
    public static final String POLICY = "sync_id/menu_sync: -1=negative/unknown, 0=player inventory, 1=any positive container; wait_ms representatives: 0=zero, 1=(0,2000), 2000=[2000,5000), 5000=[5000,infinity); not inferred cooldown thresholds. Dynamic inventory/slot container IDs normalized. Packet order and counts, screen types, slots, item/count retained.";
    public static JsonElement apply(JsonElement value) { return walk(value, ""); }
    private static JsonElement walk(JsonElement value, String key) {
        if (value == null || value.isJsonNull()) return JsonNull.INSTANCE;
        if (value.isJsonArray()) { JsonArray out = new JsonArray(); value.getAsJsonArray().forEach(e -> out.add(walk(e, key))); return out; }
        if (value.isJsonObject()) {
            JsonObject out = new JsonObject();
            new TreeMap<>(value.getAsJsonObject().asMap()).forEach((k, v) -> {
                String normalized = normalizeKey(k);
                JsonElement abstracted;
                if (("sync_id".equals(k) || "menu_sync".equals(k)) && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) abstracted = new JsonPrimitive(sync(v.getAsLong()));
                else if ("wait_ms".equals(k) && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) { long n = v.getAsLong(); abstracted = new JsonPrimitive(n <= 0 ? 0 : n < 2000 ? 1 : n < 5000 ? 2000 : 5000); }
                else if (("before".equals(k) || "after".equals(k)) && ("menu_sync".equals(key) || "sync_id".equals(key)) && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) abstracted = new JsonPrimitive(sync(v.getAsLong()));
                else abstracted = walk(v, k);
                // A collision cannot silently overwrite evidence; keep a bounded ordered array of values.
                if (out.has(normalized)) { JsonArray collision = new JsonArray(); collision.add(out.get(normalized)); collision.add(abstracted); out.add(normalized, collision); }
                else out.add(normalized, abstracted);
            });
            return out;
        }
        return value.deepCopy();
    }
    private static String normalizeKey(String key) {
        if (key.matches("inventory:-?[0-9]{1,6}")) return "inventory:" + sync(Long.parseLong(key.substring(10)));
        if (key.matches("slot:-?[0-9]{1,6}:-?[0-9]{1,6}")) { String[] parts = key.split(":"); return "slot:" + sync(Long.parseLong(parts[1])) + ":" + parts[2]; }
        return key;
    }
    private static int sync(long value) { return value < 0 ? -1 : value == 0 ? 0 : 1; }
}
