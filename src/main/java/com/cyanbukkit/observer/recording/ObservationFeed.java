package com.cyanbukkit.observer.recording;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Local-only, bounded observation history. No network, files, game objects or client prediction. */
public final class ObservationFeed {
    public static final int DEFAULT_EVENT_LIMIT = 512;
    public static final int DEFAULT_MENU_LIMIT = 32;
    public static final int MAX_MENU_SLOTS = 256;
    private static final int MAX_TRACKED_MENUS = 8;
    private final int eventLimit;
    private final int menuLimit;
    private final Deque<Event> events = new ArrayDeque<>();
    private final Deque<Event> importantEvents = new ArrayDeque<>();
    private final Map<Long, Map<String, Object>> menuHistory = new LinkedHashMap<>();
    private final Map<Integer, Menu> tracked = new LinkedHashMap<>();
    private long startedNs = System.nanoTime();
    private long sequence;
    private long generation;
    private long s2c;
    private long c2s;
    private long state;
    private Integer activeSync;

    public record Event(long sequence, long elapsedNs, String kind, String direction,
                        String packetId, String summary, Map<String, Object> details) {}

    public ObservationFeed() { this(DEFAULT_EVENT_LIMIT, DEFAULT_MENU_LIMIT); }

    public ObservationFeed(int eventLimit, int menuLimit) {
        if (eventLimit < 1 || eventLimit > 4096 || menuLimit < 1 || menuLimit > 128)
            throw new IllegalArgumentException("Invalid observation history limits");
        this.eventLimit = eventLimit;
        this.menuLimit = menuLimit;
    }

    /** Counters are incremented only here: one packet event = one packet, not one derived diff. */
    public synchronized Event record(String kind, String direction, String packetId, Map<String, ?> fields) {
        String k = bounded(kind, 80);
        String d = bounded(direction, 20);
        String id = bounded(packetId, 256);
        if ("packet".equals(k)) {
            if ("S2C".equals(d)) s2c++;
            else if ("C2S".equals(d)) c2s++;
        } else if ("STATE".equals(d) || k.endsWith("_diff") || "semantic_action".equals(k)) state++;
        Map<String, Object> details = immutableFields(fields);
        String summary = summary(k, d, id, details);
        Event event = new Event(++sequence, Math.max(0, System.nanoTime() - startedNs), k, d, id, summary, details);
        if (events.size() == eventLimit) events.removeFirst();
        events.addLast(event);
        if (!"packet".equals(k) || !isBackgroundPacket(id)) {
            if (importantEvents.size() == Math.min(eventLimit, DEFAULT_EVENT_LIMIT)) importantEvents.removeFirst();
            importantEvents.addLast(event);
        }
        return event;
    }

    /**
     * Only decoded S2C inventory packets update server-observed menus. The caller records any
     * returned snapshot as a separate local-only menu_snapshot event. C2S is never server truth.
     */
    public synchronized Map<String, Object> acceptPacket(String direction, String packetId, Map<String, ?> fields) {
        if (!"S2C".equals(direction) || fields == null) return Map.of();
        String id = packetId == null ? "" : packetId.substring(packetId.lastIndexOf(':') + 1);
        int sync = integer(fields.get("sync_id"), 0);
        Menu menu;
        switch (id) {
            case "open_screen" -> {
                if (activeSync != null && activeSync != sync) tracked.remove(activeSync);
                menu = new Menu(sync, ++generation);
                menu.title = fields.get("title") instanceof String s ? bounded(s, 2048) : "";
                Budget titleBudget = new Budget();
                menu.titleText = freeze(fields.get("title_text"), 0, titleBudget);
                menu.titleTextTruncated = titleBudget.truncated;
                menu.titleKnown = fields.containsKey("title");
                menu.screenType = fields.get("screen_type") instanceof String s ? bounded(s, 256) : "unknown";
                menu.opened = true;
                menu.truncated = Boolean.TRUE.equals(fields.get("truncated"))
                        || fields.get("title") instanceof String s && s.length() > 2048;
                tracked.put(sync, menu); // A reused sync ID must never retain prior title, slots or cursor.
                activeSync = sync;
            }
            case "container_set_content", "inventory" -> {
                menu = menu(sync);
                int revision = integer(fields.get("revision"), -1);
                if (stale(menu, revision)) return Map.of();
                boolean stacksKnown = fields.get("stacks") instanceof List<?>;
                List<?> stacks = stacksKnown ? (List<?>) fields.get("stacks") : List.of();
                menu.slots.clear();
                int size = Math.min(stacks.size(), MAX_MENU_SLOTS);
                for (int i = 0; i < size; i++) menu.slots.add(slot(i, stacks.get(i), true));
                menu.slotCount = Math.max(stacks.size(), integer(fields.get("slot_count"), stacks.size()));
                menu.fullContents = stacksKnown;
                menu.contentsCaptureFailed = !stacksKnown || captureFailed(fields);
                menu.contentsTruncated = stacks.size() > MAX_MENU_SLOTS || menu.slotCount > size
                        || Boolean.TRUE.equals(fields.get("stacks_truncated"));
                menu.cursor = fields.containsKey("cursor") ? immutableStack(fields.get("cursor")) : Map.of();
                menu.cursorKnown = fields.containsKey("cursor");
                if (revision >= 0) menu.revision = revision;
            }
            case "container_set_slot", "screen_handler_slot_update", "set_player_inventory", "player_inventory" -> {
                int slot = integer(fields.get("slot"), -1);
                if (sync == -1 && slot == -1) {
                    menu = menu(activeSync == null ? 0 : activeSync);
                    menu.cursor = immutableStack(fields.get("stack"), fields);
                    menu.cursorKnown = fields.containsKey("stack");
                } else {
                    boolean playerInventory = sync == -2 || id.equals("set_player_inventory") || id.equals("player_inventory");
                    if (playerInventory) { sync = 0; slot = playerHandlerSlot(slot); }
                    if (slot < 0) return Map.of();
                    menu = menu(sync);
                    // PlayerInventory updates carry no ScreenHandler revision, including legacy sync=-2.
                    int revision = playerInventory ? -1 : integer(fields.get("revision"), -1);
                    if (stale(menu, revision)) return Map.of();
                    if (slot >= MAX_MENU_SLOTS) {
                        menu.contentsTruncated = true;
                        menu.slotCount = Math.max(menu.slotCount, slot + 1);
                    } else {
                        if (slot >= menu.slots.size()) menu.fullContents = false;
                        while (menu.slots.size() <= slot) menu.slots.add(slot(menu.slots.size(), Map.of(), false));
                        menu.slots.set(slot, Map.of("slot", slot, "known", true,
                                "stack", immutableStack(fields.get("stack"), fields)));
                        menu.slotCount = Math.max(menu.slotCount, slot + 1);
                    }
                    if (revision >= 0) menu.revision = revision;
                }
            }
            case "set_cursor_item", "cursor_item" -> {
                menu = menu(activeSync == null ? 0 : activeSync);
                menu.cursor = immutableStack(fields.get("cursor"), fields);
                menu.cursorKnown = fields.containsKey("cursor");
            }
            case "container_set_data", "screen_handler_property_update" -> {
                int property = integer(fields.get("property"), -1);
                if (property < 0 || !fields.containsKey("value")) return Map.of();
                menu = menu(sync);
                if (menu.properties.size() >= 64 && !menu.properties.containsKey(String.valueOf(property))) {
                    menu.propertiesTruncated = true;
                } else menu.properties.put(String.valueOf(property), integer(fields.get("value"), 0));
            }
            case "container_close", "close_screen" -> {
                menu = tracked.remove(sync);
                if (menu == null) return Map.of();
                menu.closed = true;
                if (Objects.equals(activeSync, sync)) activeSync = null;
            }
            default -> { return Map.of(); }
        }
        while (tracked.size() > MAX_TRACKED_MENUS) tracked.remove(tracked.keySet().iterator().next());
        menu.limitDetails();
        Map<String, Object> snapshot = menu.snapshot();
        menuHistory.put(menu.generation, snapshot);
        while (menuHistory.size() > menuLimit) menuHistory.remove(menuHistory.keySet().iterator().next());
        return snapshot;
    }

    /** Oldest first; both collections and nested details are immutable. */
    public synchronized List<Event> snapshot() { return List.copyOf(events); }
    /** Independent ring: particle/movement chatter cannot evict the latest important observations. */
    public synchronized List<Event> importantSnapshot() { return List.copyOf(importantEvents); }
    /** Latest snapshot for each of the most recent distinct menu generations, oldest opening first. */
    public synchronized List<Map<String, Object>> menus() { return List.copyOf(menuHistory.values()); }
    public synchronized Map<String, Long> counts() { return Map.of("S2C", s2c, "C2S", c2s, "STATE", state); }
    public synchronized Map<String, Object> currentMenu() {
        Menu menu = activeSync == null ? null : tracked.get(activeSync);
        return menu == null ? Map.of() : menu.snapshot();
    }

    public synchronized void reset() {
        events.clear(); importantEvents.clear(); menuHistory.clear(); tracked.clear(); activeSync = null;
        sequence = 0; generation = 0; s2c = 0; c2s = 0; state = 0; startedNs = System.nanoTime();
    }

    /** UI priority only. Every packet is still counted and the caller may persist all of them. */
    public static boolean isBackgroundPacket(String packetId) {
        String id = packetId == null ? "" : packetId.substring(packetId.lastIndexOf(':') + 1);
        if (id.contains("interact") || id.equals("player_action") || id.startsWith("container_")
                || id.equals("open_screen") || id.contains("held_item") || id.contains("selected_slot")) return false;
        return id.contains("particle") || id.contains("keep_alive") || id.equals("ping") || id.equals("pong")
                || id.contains("tick") || id.contains("entity") || id.contains("chunk")
                || id.startsWith("move_player") || id.startsWith("player_move")
                || id.equals("player_rotation") || id.equals("player_position") || id.equals("player_position_and_rotation")
                || id.equals("player_on_ground") || id.contains("light_update") || id.contains("sound")
                || id.equals("time") || id.equals("game_time") || id.equals("rotate_head")
                || id.equals("set_entity_motion") || id.equals("set_entity_data");
    }

    private Menu menu(int sync) { return tracked.computeIfAbsent(sync, key -> new Menu(key, ++generation)); }
    private static boolean stale(Menu menu, int revision) {
        if (revision < 0 || menu.revision < 0) return false;
        // ScreenHandler.nextRevision wraps at 32768. Equal revisions can update several slots.
        int delta = (revision - menu.revision) & 32767;
        return delta >= 16384; // Older, or exactly half a cycle away (ambiguous).
    }
    private static int playerHandlerSlot(int slot) {
        if (slot >= 0 && slot <= 8) return slot + 36;
        if (slot >= 9 && slot <= 35) return slot;
        if (slot >= 36 && slot <= 39) return 44 - slot;
        return slot == 40 ? 45 : -1;
    }
    private static int integer(Object value, int fallback) { return value instanceof Number n ? n.intValue() : fallback; }
    private static Map<String, Object> slot(int index, Object stack, boolean known) {
        return Map.of("slot", index, "known", known, "stack", known ? immutableStack(stack) : Map.of());
    }
    private static boolean captureFailed(Map<?, ?> fields) {
        Object errors = fields.get("capture_errors");
        return errors instanceof List<?> list && !list.isEmpty()
                || errors != null && !(errors instanceof List<?>)
                || fields.containsKey("omitted") || Boolean.FALSE.equals(fields.get("item_data_complete"));
    }

    private static String summary(String kind, String direction, String id, Map<String, Object> details) {
        StringBuilder text = new StringBuilder(kind).append(' ').append(direction);
        if (!id.isEmpty()) text.append(' ').append(id);
        for (String key : new String[]{"action", "title", "sync_id", "revision", "slot", "status", "health", "food",
                "score_value", "objective", "score_holder", "display_slot", "objective_mode", "team_operation", "score_reset",
                "bossbar_action", "progress", "overlay", "particle_count"}) {
            Object value = details.get(key);
            if (value instanceof String || value instanceof Number || value instanceof Boolean)
                text.append(' ').append(key).append('=').append(bounded(String.valueOf(value), 100));
        }
        if (details.get("stacks") instanceof List<?> stacks) text.append(" slots=").append(stacks.size());
        return bounded(text.toString(), 512);
    }

    private static String bounded(String text, int length) {
        if (text == null) return "";
        return text.length() <= length ? text : text.substring(0, length);
    }

    /** Defensive bounded copying without calling toString on unknown objects or packets. */
    private static Map<String, Object> immutableFields(Map<String, ?> fields) {
        Budget budget = new Budget();
        Object value = freeze(fields == null ? Map.of() : fields, 0, budget);
        @SuppressWarnings("unchecked") Map<String, Object> result = (Map<String, Object>) value;
        if (!budget.truncated) return result;
        Map<String, Object> marked = new LinkedHashMap<>(result);
        marked.put("details_truncated", true);
        return Collections.unmodifiableMap(marked);
    }
    private static Object immutableStack(Object value, Map<String, ?> packetFields) {
        Object frozen = immutableStack(value);
        if (!captureFailed(packetFields)) return frozen;
        @SuppressWarnings("unchecked") Map<String, Object> stack = (Map<String, Object>) frozen;
        Map<String, Object> failed = new LinkedHashMap<>(stack);
        failed.put("item_data_complete", false);
        failed.put("capture_errors", List.of("packet_item_capture_incomplete"));
        failed.put("binary_payload_complete", false);
        return Collections.unmodifiableMap(failed);
    }
    private static Object immutableStack(Object value) {
        Budget budget = new Budget();
        Object frozen = freeze(value, 0, budget);
        if (!(frozen instanceof Map<?, ?> map)) return Map.of("item_data_complete", false,
                "capture_errors", List.of("invalid_stack_details"), "binary_payload_complete", false);
        if (!budget.truncated) return frozen;
        Map<String, Object> marked = new LinkedHashMap<>();
        for (var entry : map.entrySet()) marked.put((String) entry.getKey(), entry.getValue());
        marked.put("details_truncated", true);
        marked.put("truncated", true);
        if (!map.containsKey("item_data_complete")) marked.put("item_data_complete", false);
        marked.put("binary_payload_complete", false);
        return Collections.unmodifiableMap(marked);
    }
    private static boolean itemDataDropped(Map<?, ?> source, Map<String, Object> copy, List<String> fields) {
        if (source.containsKey("slots") && source.containsKey("cursor")) {
            if (!(source.get("slots") instanceof List<?> original) || !(copy.get("slots") instanceof List<?> captured)
                    || captured.size() != original.size() || !Menu.itemComplete(copy.get("cursor"))) return true;
            for (Object slot : captured) {
                if (!(slot instanceof Map<?, ?> map) || !Menu.itemComplete(map.get("stack"))) return true;
            }
            return false; // Title/property/UI-only truncation is not loss of raw item data.
        }
        for (String field : fields) {
            // These are the old bounded UI projection, not the separately captured raw item data.
            if (!switch (field) {
                case "display_name", "display_name_text", "lore", "lore_text", "lore_line_count",
                        "components", "component_count", "omitted_components", "component_policy", "tooltip_scope",
                        "truncated", "redacted", "style_details_omitted", "detail_budget_bytes", "local_only",
                        "binary_payload_complete" -> true;
                default -> false;
            }) return true;
        }
        return false;
    }
    private static Object freeze(Object value, int depth, Budget budget) {
        if (depth > 12 || --budget.nodes < 0) { budget.truncate(); return "[truncated]"; }
        if (value == null || value instanceof Boolean) return value;
        if (value instanceof Number n) {
            if (n instanceof Byte || n instanceof Short || n instanceof Integer || n instanceof Long
                    || n instanceof Float || n instanceof Double) return n;
            budget.truncate();
            return "[unsupported_number]";
        }
        if (value instanceof String s) {
            int length = Math.min(s.length(), Math.min(16384, Math.max(0, budget.characters)));
            budget.characters -= length;
            if (length < s.length()) budget.truncate();
            return s.substring(0, length);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            List<String> truncatedFields = new ArrayList<>();
            int count = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (++count > 96 || budget.nodes <= 0) {
                    budget.truncate(); truncatedFields.add("[remaining_fields]"); break;
                }
                if (entry.getKey() instanceof String key) {
                    int before = budget.truncations;
                    String safeKey = bounded(key, 128);
                    if (!safeKey.equals(key)) budget.truncate();
                    copy.put(safeKey, freeze(entry.getValue(), depth + 1, budget));
                    if (budget.truncations != before) truncatedFields.add(safeKey);
                } else { budget.truncate(); truncatedFields.add("[unsupported_key]"); }
            }
            if (!truncatedFields.isEmpty()) {
                copy.put("details_truncated", true);
                copy.put("truncated_fields", List.copyOf(truncatedFields));
                if (map.containsKey("item_data_complete")) {
                    boolean rawDropped = itemDataDropped(map, copy, truncatedFields);
                    copy.put("item_data_complete", Boolean.TRUE.equals(map.get("item_data_complete")) && !rawDropped);
                    if (rawDropped && map.containsKey("raw_data_truncated")) copy.put("raw_data_truncated", true);
                    copy.put("truncated", true);
                    if (map.containsKey("items_truncated")) copy.put("items_truncated", true);
                    // Read original metadata, not the string possibly emptied by the character budget.
                    if (map.containsKey("status")) copy.put("status", "closed".equals(map.get("status")) ? "closed" : "truncated");
                }
                if (map.containsKey("binary_payload_complete")) copy.put("binary_payload_complete", false);
            }
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>();
            int count = Math.min(list.size(), 512);
            for (int i = 0; i < count && budget.nodes > 0; i++) copy.add(freeze(list.get(i), depth + 1, budget));
            if (copy.size() < list.size()) budget.truncate();
            return Collections.unmodifiableList(copy);
        }
        budget.truncate();
        return "[unsupported_object_omitted]";
    }
    private static final class Budget {
        int nodes = 8192, characters = 65536, truncations;
        boolean truncated;
        void truncate() { truncated = true; truncations++; }
    }

    private static final class Menu {
        final int sync;
        final long generation;
        final List<Map<String, Object>> slots = new ArrayList<>();
        final Map<String, Integer> properties = new LinkedHashMap<>();
        String title = "";
        String screenType = "unknown";
        Object titleText = Map.of();
        Object cursor = Map.of();
        int revision = -1;
        int slotCount;
        boolean titleKnown, cursorKnown, fullContents, opened, closed, truncated, contentsTruncated, propertiesTruncated;
        boolean titleTextTruncated, contentsCaptureFailed;
        Menu(int sync, long generation) { this.sync = sync; this.generation = generation; }
        private static boolean marked(Object value, String key) {
            return value instanceof Map<?, ?> map && Boolean.TRUE.equals(map.get(key));
        }
        private static boolean itemComplete(Object value) {
            return value instanceof Map<?, ?> map && Boolean.TRUE.equals(map.get("item_data_complete"))
                    && !marked(value, "raw_data_truncated") && !marked(value, "raw_data_redacted") && !captureFailed(map);
        }
        private static boolean incompleteCapture(Object value) {
            return value instanceof Map<?, ?> map && captureFailed(map);
        }
        void limitDetails() {
            // Preserve every slot and strict item/count; discard only local rich detail past 2 MiB.
            long bytes = estimatedBytes(titleText) + estimatedBytes(title) + estimatedBytes(cursor) + 4096;
            for (int i = 0; i < slots.size(); i++) {
                Map<String, Object> slot = slots.get(i);
                long size = estimatedBytes(slot);
                if (bytes + size > 2 * 1024 * 1024L) {
                    Object value = slot.get("stack");
                    Map<String, Object> minimal = new LinkedHashMap<>();
                    if (value instanceof Map<?, ?> stack) {
                        for (String key : new String[]{"item", "count", "empty", "redacted"})
                            if (stack.containsKey(key)) minimal.put(key, stack.get(key));
                    }
                    minimal.put("local_only", true); minimal.put("truncated", true);
                    minimal.put("item_data_complete", false);
                    minimal.put("truncated_fields", List.of("[item_details]"));
                    minimal.put("binary_payload_complete", false); minimal.put("omitted", "menu_aggregate_detail_budget");
                    Map<String, Object> replacement = Map.of("slot", i, "known", slot.get("known"),
                            "stack", Collections.unmodifiableMap(minimal));
                    slots.set(i, replacement); size = estimatedBytes(replacement);
                }
                bytes += size;
            }
        }
        private static long estimatedBytes(Object value) {
            if (value instanceof String s) return 6L * s.length() + 2;
            if (value instanceof Map<?, ?> map) {
                long bytes = 2;
                for (var entry : map.entrySet()) bytes += estimatedBytes(entry.getKey()) + estimatedBytes(entry.getValue()) + 2;
                return bytes;
            }
            if (value instanceof List<?> list) { long bytes = 2; for (Object item : list) bytes += estimatedBytes(item) + 1; return bytes; }
            return 32;
        }
        Map<String, Object> snapshot() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("local_only", true);
            result.put("source", "decoded_server_packets_not_hidden_server_state");
            result.put("generation", generation); result.put("sync_id", sync); result.put("revision", revision);
            result.put("screen_type", screenType); result.put("title", title); result.put("title_text", titleText);
            result.put("title_known", titleKnown); result.put("slot_count", slotCount);
            result.put("slots", List.copyOf(slots)); result.put("cursor", cursor); result.put("cursor_known", cursorKnown);
            result.put("properties", Map.copyOf(properties)); result.put("properties_truncated", propertiesTruncated);
            boolean contentsComplete = fullContents && !contentsTruncated && !contentsCaptureFailed;
            boolean itemsTruncated = marked(cursor, "truncated") || marked(cursor, "details_truncated");
            boolean detailTruncated = truncated || propertiesTruncated || titleTextTruncated
                    || marked(titleText, "truncated") || marked(titleText, "details_truncated") || itemsTruncated;
            boolean redacted = marked(titleText, "redacted") || marked(cursor, "redacted");
            boolean itemDataComplete = contentsComplete && cursorKnown && itemComplete(cursor);
            boolean partial = contentsCaptureFailed || incompleteCapture(cursor);
            boolean rawItemSchema = cursor instanceof Map<?, ?> cursorMap && cursorMap.containsKey("item_data_complete");
            for (Map<String, Object> slot : slots) {
                Object stack = slot.get("stack");
                itemsTruncated |= marked(stack, "truncated") || marked(stack, "details_truncated");
                detailTruncated |= itemsTruncated;
                redacted |= marked(stack, "redacted");
                itemDataComplete &= Boolean.TRUE.equals(slot.get("known")) && itemComplete(stack);
                partial |= incompleteCapture(stack);
                rawItemSchema |= stack instanceof Map<?, ?> stackMap && stackMap.containsKey("item_data_complete");
            }
            // Old summary-only fixtures keep their status; they never gain a raw-data completeness claim.
            partial |= rawItemSchema && fullContents && !itemDataComplete;
            result.put("contents_complete", contentsComplete);
            result.put("item_data_complete", itemDataComplete);
            result.put("items_truncated", itemsTruncated);
            result.put("completeness_scope", "contents_complete_means_slot_coverage_not_complete_text_components_or_binary_payload");
            result.put("item_data_completeness_scope", "all_known_slots_and_cursor_retain_complete_raw_item_data_ui_summary_flags_are_separate");
            result.put("item_data_source", "bounded_ui_copy_authoritative_raw_item_data_is_in_original_local_jsonl");
            result.put("truncated", detailTruncated || contentsTruncated);
            result.put("redacted", redacted);
            result.put("status", closed ? "closed" : detailTruncated || contentsTruncated ? "truncated" : partial ? "partial"
                    : !opened ? "unknown" : fullContents ? "complete"
                    : slots.isEmpty() ? "opening/awaiting_contents" : "awaiting_contents");
            result.put("binary_payload_complete", false);
            return Collections.unmodifiableMap(result);
        }
    }
}
