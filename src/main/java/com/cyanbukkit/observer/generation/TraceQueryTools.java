package com.cyanbukkit.observer.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Read-only, bounded query tools over one local JSONL trace, exposed to the AI as function calls.
 * Never sends data anywhere by itself; results are bounded excerpts returned to the request loop.
 * When allowText is false, every recorded text/identity field is withheld from results.
 */
public final class TraceQueryTools {
    public static final int MAX_RESULT_BYTES = 12 * 1024;
    public static final int MAX_GAMEPLAY_BYTES = 48 * 1024;
    private static final long MAX_FILE_BYTES = 1024L * 1024 * 1024;
    private static final long MAX_ROWS = 5_000_000;
    private static final int MAX_QUERY_LIMIT = 50;
    private static final Set<String> TEXT_KEYS = Set.of("title", "title_raw", "title_text", "name_raw", "name_text",
            "display_name", "display_name_raw", "display_name_text", "display_raw", "display_text",
            "message_raw", "message_text", "actionbar_raw", "actionbar_text", "subtitle_raw", "subtitle_text",
            "unsigned_content_raw", "unsigned_content_text", "tab_header_raw", "tab_header_text",
            "tab_footer_raw", "tab_footer_text", "prefix_raw", "prefix_text", "suffix_raw", "suffix_text",
            "score_holder", "objective", "team", "sender_uuid", "bossbar_id", "player_names");

    private final Path trace;
    private final boolean allowText;
    private volatile JsonObject overview;

    public TraceQueryTools(Path trace, boolean allowText) {
        this.trace = trace.toAbsolutePath().normalize();
        this.allowText = allowText;
    }

    /** OpenAI Chat Completions tools schema. */
    public JsonArray definitions() {
        JsonArray tools = new JsonArray();
        tools.add(tool("trace_overview", "录制总览：事件总数、时长、各包类型与方向计数。第一步必看，用于判断玩法类型。",
                new JsonObject()));
        tools.add(tool("query_events", "按条件列出事件。参数可选：packet_id(子串匹配，如 set_score)、kind、direction(S2C/C2S)、start_ms、end_ms、limit(<=50)。",
                objectProps(Map.of(
                        "packet_id", stringProp("包ID子串，如 minecraft:set_score 或 score"),
                        "kind", stringProp("事件类型，如 packet / menu_snapshot"),
                        "direction", stringProp("S2C 或 C2S"),
                        "start_ms", numberProp("起始毫秒"), "end_ms", numberProp("结束毫秒"),
                        "limit", numberProp("返回条数上限，最大50")))));
        tools.add(tool("search_text", "在录制文本（菜单标题/聊天/BossBar名/计分板文字等）中搜索关键词。参数：keyword(必填)、limit(<=20)。需文字授权。",
                objectProps(Map.of("keyword", stringProp("搜索关键词"), "limit", numberProp("返回条数上限，最大20")))));
        tools.add(tool("scoreboard_view", "计分板重建视图：目标及显示名、槽位占用、各持有者最终分数。文字需授权。",
                new JsonObject()));
        tools.add(tool("bossbar_view", "BossBar 重建视图：每个 BossBar 的名称、进度、颜色、样式、是否已移除。文字需授权。",
                new JsonObject()));
        tools.add(tool("chat_log", "最近聊天与系统消息（最多30条）。文字需授权。",
                objectProps(Map.of("limit", numberProp("返回条数上限，最大30")))));
        return tools;
    }

    /** Executes one tool call. Always returns a bounded JSON string, never throws to the request loop. */
    public String execute(String name, String argumentsJson) {
        try {
            JsonObject args = argumentsJson == null || argumentsJson.isBlank() ? new JsonObject()
                    : JsonParser.parseString(argumentsJson).getAsJsonObject();
            JsonObject result = switch (name) {
                case "trace_overview" -> overview();
                case "query_events" -> queryEvents(args);
                case "search_text" -> searchText(args);
                case "scoreboard_view" -> scoreboardView();
                case "bossbar_view" -> bossbarView();
                case "chat_log" -> chatLog(args);
                default -> error("unknown_tool", "未知工具：" + name);
            };
            String json = result.toString();
            if (json.getBytes(StandardCharsets.UTF_8).length <= MAX_RESULT_BYTES) return json;
            JsonObject clipped = new JsonObject();
            clipped.addProperty("truncated", true);
            clipped.addProperty("partial_json_prefix", json.substring(0, Math.min(json.length(), MAX_RESULT_BYTES / 2)));
            return clipped.toString();
        } catch (IOException e) {
            return error("trace_unreadable", e.getMessage() == null ? "录制读取失败" : e.getMessage()).toString();
        } catch (RuntimeException | StackOverflowError e) {
            return error("tool_error", "工具执行失败；请更换参数重试").toString();
        }
    }

    private JsonObject overview() throws IOException {
        JsonObject cached = overview;
        if (cached != null) return cached.deepCopy();
        JsonObject result = new JsonObject();
        Map<String, Long> kinds = new TreeMap<>(), packets = new TreeMap<>();
        long[] rows = {0}; long[] first = {-1}; long[] last = {-1};
        scan(line -> {
            JsonObject row = parse(line);
            if (row == null) return;
            String kind = string(row, "kind");
            kinds.merge(kind, 1L, Long::sum);
            JsonObject fields = object(row, "fields");
            if ("packet".equals(kind))
                packets.merge(string(fields, "direction") + ":" + string(fields, "packet_id"), 1L, Long::sum);
            long elapsed = number(row, "elapsed_ns", -1);
            if (elapsed >= 0) { if (first[0] < 0) first[0] = elapsed; last[0] = elapsed; }
            rows[0]++;
        });
        result.addProperty("total_records", rows[0]);
        result.addProperty("span_ms", first[0] < 0 ? 0 : (last[0] - first[0]) / 1_000_000);
        result.addProperty("first_ms", Math.max(0, first[0] / 1_000_000));
        result.addProperty("last_ms", Math.max(0, last[0] / 1_000_000));
        result.addProperty("text_authorized", allowText);
        result.add("kinds", counts(kinds, 32));
        result.add("top_packets", counts(packets, 40));
        overview = result.deepCopy();
        return result;
    }

    /** Mandatory host-built projection, independent of whether the model chooses to call tools. */
    public JsonObject gameplayEvidence() throws IOException {
        JsonObject summary = overview();
        long first = summary.get("first_ms").getAsLong(), last = summary.get("last_ms").getAsLong();
        long width = Math.max(1, (last - first) / 6 + 1);
        Map<String, List<JsonObject>> samples = new TreeMap<>();
        Map<String, Long> totals = new TreeMap<>();
        long[] lineNumber = {0}, invalid = {0};
        scan(line -> {
            long lineId = ++lineNumber[0];
            JsonObject row = parse(line);
            if (row == null) { invalid[0]++; return; }
            JsonObject fields = object(row, "fields");
            String packet = string(fields, "packet_id");
            String category = gameplayCategory(packet, string(row, "kind"));
            if (category == null) return;
            long elapsed = number(row, "elapsed_ns", 0) / 1_000_000;
            int window = (int) Math.clamp((elapsed - first) / width, 0, 5);
            String key = window + ":" + category;
            totals.merge(key, 1L, Long::sum);
            JsonObject event = new JsonObject();
            event.addProperty("evidence_id", "play-line-" + lineId);
            event.addProperty("seq", number(row, "seq", -1));
            event.addProperty("elapsed_ms", elapsed);
            event.addProperty("category", category);
            event.addProperty("packet_id", packet);
            event.add("fields", gameplayFields(fields, 0));
            List<JsonObject> selected = samples.computeIfAbsent(key, ignored -> new ArrayList<>());
            if (selected.size() < 2) selected.add(event);
            else selected.set(1, event); // Always retain the end of each window, never just the menu prefix.
        });
        JsonObject result = new JsonObject();
        result.addProperty("schema", "gameplay-evidence-v1");
        result.addProperty("text_authorized", allowText);
        result.addProperty("first_ms", first);
        result.addProperty("last_ms", last);
        result.addProperty("invalid_rows", invalid[0]);
        result.addProperty("truncated", invalid[0] > 0);
        JsonArray windows = new JsonArray(), events = new JsonArray();
        long omitted = 0;
        for (var entry : totals.entrySet()) {
            int window = Integer.parseInt(entry.getKey().substring(0, 1));
            JsonObject bucket = new JsonObject();
            bucket.addProperty("window", window);
            bucket.addProperty("start_ms", first + width * window);
            bucket.addProperty("end_ms", Math.min(last, first + width * (window + 1) - 1));
            bucket.addProperty("category", entry.getKey().substring(2));
            bucket.addProperty("count", entry.getValue());
            windows.add(bucket);
            omitted += entry.getValue() - samples.get(entry.getKey()).size();
        }
        samples.values().stream().flatMap(List::stream)
                .sorted(java.util.Comparator.comparingLong(e -> e.get("elapsed_ms").getAsLong())).forEach(events::add);
        result.add("windows", windows);
        result.add("events", events);
        result.addProperty("omitted_events", omitted);
        result.addProperty("scope", "Bounded client observations across six time windows; not server truth or full gameplay coverage. Raw NBT and unapproved text are excluded.");
        if (result.toString().getBytes(StandardCharsets.UTF_8).length > MAX_GAMEPLAY_BYTES)
            throw new IOException("玩法证据超过 48 KiB；未截断录制结尾");
        return result;
    }

    private static String gameplayCategory(String packet, String kind) {
        if (kind.equals("semantic_action")) return "interaction";
        if (!kind.equals("packet")) return null;
        if (packet.matches(".*(chat|action_bar|title|subtitle).*")) return "messages";
        if (packet.matches(".*(score|objective|team|boss_event).*")) return "round_display";
        if (packet.matches(".*(equipment|inventory|container_set_slot|container_set_content|set_player_inventory|held_slot|carried_item).*")) return "equipment";
        if (packet.matches(".*(interact|attack|damage|explod|entity_event|entity_status).*")) return "combat";
        if (packet.matches(".*(respawn|game_event|health|position|teleport|disconnect|experience).*")
                && !packet.contains("move") && !packet.contains("entity") && !packet.contains("spawn")) return "lifecycle";
        if (packet.matches(".*(use_item|player_action|swing|use_entity).*")) return "interaction";
        if (packet.matches(".*(block_update|block_event|remove_entities).*")) return "world_changes";
        return null;
    }

    private static final Set<String> GAMEPLAY_FIELDS = Set.of(
            "direction", "action", "hand", "entity_id", "entity_type", "health", "food",
            "progress", "color", "style", "bossbar_action", "score_value", "objective_mode",
            "team_operation", "player_list_operation", "player_count", "slot", "selected_slot",
            "stack", "stacks", "equipment_slot", "item", "item_id", "id", "count", "empty", "equipment", "equipment_slots",
            "slot_count", "overlay", "value", "reason", "game_mode", "event", "event_id",
            "experience_level", "cooldown_ticks", "block", "type");
    private static final Set<String> GAMEPLAY_TEXT = Set.of("title", "title_text", "subtitle_text",
            "name_text", "display_name", "message_text", "unsigned_content_text", "actionbar_text",
            "score_holder", "objective");

    private JsonObject gameplayFields(JsonObject fields, int depth) {
        JsonObject out = new JsonObject();
        for (var entry : fields.entrySet()) {
            String key = entry.getKey();
            JsonElement value = entry.getValue();
            if (allowText && GAMEPLAY_TEXT.contains(key)) {
                String text = textOf(value);
                if (text != null) {
                    out.addProperty(key, text.substring(0, Math.min(96, text.length())));
                    if (text.length() > 96) out.addProperty("text_truncated", true);
                }
            } else if (GAMEPLAY_FIELDS.contains(key)) {
                if (value.isJsonPrimitive()) {
                    if (!value.getAsJsonPrimitive().isString() || value.getAsString().length() <= 64) out.add(key, value);
                    else out.addProperty("fields_truncated", true);
                } else if (value.isJsonObject() && depth < 3) out.add(key, gameplayFields(value.getAsJsonObject(), depth + 1));
                else if (value.isJsonArray() && depth < 2) {
                    JsonArray items = new JsonArray();
                    int limit = key.equals("stacks") ? 9 : 6;
                    for (JsonElement item : value.getAsJsonArray()) {
                        if (items.size() >= limit) { out.addProperty("items_truncated", true); break; }
                        if (item.isJsonObject()) items.add(gameplayFields(item.getAsJsonObject(), depth + 1));
                        else if (item.isJsonPrimitive() && item.toString().length() <= 64) items.add(item);
                    }
                    out.add(key, items);
                }
            }
        }
        return out;
    }

    private JsonObject queryEvents(JsonObject args) throws IOException {
        String packetFilter = string(args, "packet_id").toLowerCase(java.util.Locale.ROOT);
        String kind = string(args, "kind"), direction = string(args, "direction");
        long startMs = number(args, "start_ms", -1), endMs = number(args, "end_ms", -1);
        int limit = Math.min(MAX_QUERY_LIMIT, (int) number(args, "limit", 20));
        JsonArray events = new JsonArray();
        boolean[] truncated = {false};
        scan(line -> {
            if (events.size() >= limit) { truncated[0] = true; return; }
            JsonObject row = parse(line);
            if (row == null) return;
            if (!kind.isEmpty() && !kind.equals(string(row, "kind"))) return;
            JsonObject fields = object(row, "fields");
            if (!packetFilter.isEmpty() && !string(fields, "packet_id").toLowerCase(java.util.Locale.ROOT).contains(packetFilter)) return;
            if (!direction.isEmpty() && !direction.equals(string(fields, "direction"))) return;
            long elapsed = number(row, "elapsed_ns", -1);
            if (startMs >= 0 && elapsed < startMs * 1_000_000L) return;
            if (endMs >= 0 && elapsed > endMs * 1_000_000L) return;
            JsonObject event = new JsonObject();
            event.addProperty("seq", number(row, "seq", -1));
            event.addProperty("elapsed_ms", elapsed / 1_000_000L);
            event.addProperty("kind", string(row, "kind"));
            if (fields.has("packet_id")) event.addProperty("packet_id", string(fields, "packet_id"));
            event.add("fields", sanitizeFields(fields));
            events.add(event);
        });
        JsonObject result = new JsonObject();
        result.add("events", events);
        result.addProperty("count", events.size());
        result.addProperty("truncated", truncated[0]);
        result.addProperty("text_authorized", allowText);
        return result;
    }

    private JsonObject searchText(JsonObject args) throws IOException {
        if (!allowText) return error("text_not_authorized", "录制文字未授权外发；只能使用结构性工具（trace_overview/query_events 统计字段）。");
        String keyword = string(args, "keyword");
        if (keyword.isBlank() || keyword.length() > 64) return error("invalid_arguments", "keyword 必填且不超过64字符");
        int limit = Math.min(20, (int) number(args, "limit", 10));
        String lower = keyword.toLowerCase(java.util.Locale.ROOT);
        JsonArray matches = new JsonArray();
        scan(line -> {
            if (matches.size() >= limit || !line.toLowerCase(java.util.Locale.ROOT).contains(lower)) return;
            JsonObject row = parse(line);
            if (row == null) return;
            JsonObject fields = object(row, "fields");
            for (Map.Entry<String, JsonElement> entry : fields.entrySet()) {
                if (matches.size() >= limit) break;
                JsonElement value = entry.getValue();
                String text = textOf(value);
                if (text == null) continue;
                int index = text.toLowerCase(java.util.Locale.ROOT).indexOf(lower);
                if (index < 0) continue;
                JsonObject match = new JsonObject();
                match.addProperty("elapsed_ms", number(row, "elapsed_ns", 0) / 1_000_000L);
                match.addProperty("packet_id", string(fields, "packet_id"));
                match.addProperty("field", entry.getKey());
                int from = Math.max(0, index - 80), to = Math.min(text.length(), index + keyword.length() + 80);
                match.addProperty("snippet", text.substring(from, to));
                matches.add(match);
            }
        });
        JsonObject result = new JsonObject();
        result.add("matches", matches);
        result.addProperty("count", matches.size());
        return result;
    }

    private JsonObject scoreboardView() throws IOException {
        Map<String, JsonObject> objectives = new LinkedHashMap<>();
        Map<String, String> slots = new LinkedHashMap<>();
        Map<String, Long> scores = new LinkedHashMap<>();
        scan(line -> {
            if (!line.contains("score") && !line.contains("objective")) return;
            JsonObject row = parse(line);
            if (row == null || !"packet".equals(string(row, "kind"))) return;
            JsonObject fields = object(row, "fields");
            String packet = string(fields, "packet_id");
            String objective = string(fields, "objective");
            switch (packet) {
                case "minecraft:set_objective" -> {
                    if (objective.isEmpty()) return;
                    if ("remove".equals(string(fields, "objective_mode"))) objectives.remove(objective);
                    else if (objectives.size() < 100) {
                        JsonObject entry = new JsonObject();
                        entry.addProperty("display", allowText ? string(fields, "display_name") : "[text_not_authorized]");
                        entry.addProperty("render_type", string(fields, "render_type"));
                        objectives.put(objective, entry);
                    }
                }
                case "minecraft:set_display_objective" -> {
                    String slot = string(fields, "display_slot");
                    if (slot.isEmpty() || slots.size() >= 32 && !slots.containsKey(slot)) return;
                    if (fields.has("objective_cleared") && fields.get("objective_cleared").getAsBoolean()) slots.remove(slot);
                    else slots.put(slot, objective);
                }
                case "minecraft:set_score" -> {
                    String holder = allowText ? string(fields, "score_holder") : "holder#" + Integer.toHexString(string(fields, "score_holder").hashCode());
                    if (scores.size() < 200 && !objective.isEmpty())
                        scores.put(holder + " @ " + objective, (long) number(fields, "score_value", 0));
                }
                case "minecraft:reset_score" -> {
                    String holder = allowText ? string(fields, "score_holder") : "holder#" + Integer.toHexString(string(fields, "score_holder").hashCode());
                    scores.keySet().removeIf(key -> key.startsWith(holder + " @ ")
                            && (objective.isEmpty() || key.endsWith(" @ " + objective)));
                }
                default -> { }
            }
        });
        JsonObject result = new JsonObject();
        JsonObject objectiveRows = new JsonObject();
        objectives.forEach(objectiveRows::add);
        result.add("objectives", objectiveRows);
        JsonObject slotRows = new JsonObject();
        slots.forEach(slotRows::addProperty);
        result.add("display_slots", slotRows);
        JsonObject scoreRows = new JsonObject();
        scores.forEach(scoreRows::addProperty);
        result.add("scores", scoreRows);
        result.addProperty("text_authorized", allowText);
        return result;
    }

    private JsonObject bossbarView() throws IOException {
        Map<String, JsonObject> bars = new LinkedHashMap<>();
        scan(line -> {
            if (!line.contains("boss_event")) return;
            JsonObject row = parse(line);
            if (row == null) return;
            JsonObject fields = object(row, "fields");
            if (!"minecraft:boss_event".equals(string(fields, "packet_id"))) return;
            String id = string(fields, "bossbar_id");
            String key = allowText ? id : "bar#" + Integer.toHexString(id.hashCode());
            String action = string(fields, "bossbar_action");
            if ("remove".equals(action)) { bars.remove(id); return; }
            if (!bars.containsKey(id) && bars.size() >= 32) return;
            JsonObject bar = bars.computeIfAbsent(id, k -> new JsonObject());
            if (!action.isEmpty()) bar.addProperty("last_action", action);
            if (fields.has("progress")) bar.addProperty("progress", fields.get("progress").getAsDouble());
            if (fields.has("color")) bar.addProperty("color", string(fields, "color"));
            if (fields.has("style")) bar.addProperty("style", string(fields, "style"));
            if (fields.has("name_text")) {
                JsonObject name = object(fields, "name_text");
                bar.addProperty("name", allowText ? string(name, "plain_text") : "[text_not_authorized]");
            }
            bar.addProperty("key", key);
        });
        JsonObject result = new JsonObject();
        JsonArray rows = new JsonArray();
        bars.values().forEach(rows::add);
        result.add("bossbars", rows);
        result.addProperty("count", rows.size());
        result.addProperty("text_authorized", allowText);
        return result;
    }

    private JsonObject chatLog(JsonObject args) throws IOException {
        int limit = Math.min(30, (int) number(args, "limit", 30));
        java.util.ArrayDeque<JsonObject> recent = new java.util.ArrayDeque<>();
        scan(line -> {
            if (!line.contains("chat")) return;
            JsonObject row = parse(line);
            if (row == null || !"packet".equals(string(row, "kind"))) return;
            JsonObject fields = object(row, "fields");
            String packet = string(fields, "packet_id");
            if (!Set.of("minecraft:player_chat", "minecraft:disguised_chat", "minecraft:system_chat").contains(packet)) return;
            JsonObject entry = new JsonObject();
            entry.addProperty("elapsed_ms", number(row, "elapsed_ns", 0) / 1_000_000L);
            entry.addProperty("packet_id", packet);
            if (fields.has("overlay")) entry.addProperty("overlay", fields.get("overlay").getAsBoolean());
            entry.addProperty("text", allowText ? chatText(fields) : "[text_not_authorized]");
            if (recent.size() >= limit) recent.removeFirst();
            recent.addLast(entry);
        });
        JsonObject result = new JsonObject();
        JsonArray rows = new JsonArray();
        recent.forEach(rows::add);
        result.add("messages", rows);
        result.addProperty("text_authorized", allowText);
        return result;
    }

    private static String chatText(JsonObject fields) {
        for (String key : List.of("message_text", "unsigned_content_text")) {
            JsonObject text = object(fields, key);
            String plain = string(text, "plain_text");
            if (!plain.isEmpty()) return plain;
        }
        return "";
    }

    /** Drops text/identity fields when text is not authorized; bounds nested JSON. */
    private JsonObject sanitizeFields(JsonObject fields) {
        JsonObject out = new JsonObject();
        int[] count = {0};
        for (Map.Entry<String, JsonElement> entry : fields.entrySet()) {
            if (++count[0] > 48) { out.addProperty("fields_truncated", true); break; }
            String key = entry.getKey();
            if (!allowText && (TEXT_KEYS.contains(key) || key.endsWith("_raw") || key.endsWith("_text"))) continue;
            JsonElement value = entry.getValue();
            if (value.isJsonPrimitive() || value.isJsonNull()) out.add(key, value);
            else {
                String json = value.toString();
                out.add(key, json.length() <= 512 ? value : new JsonPrimitive(json.substring(0, 512) + "…"));
            }
        }
        return out;
    }

    private interface LineConsumer { void accept(String line) throws IOException; }

    private void scan(LineConsumer consumer) throws IOException {
        if (!Files.isRegularFile(trace)) throw errorTask("录制文件不存在");
        if (Files.size(trace) > MAX_FILE_BYTES) throw errorTask("录制超过 1 GiB 工具扫描上限");
        long[] rows = {0};
        try (BufferedReader reader = Files.newBufferedReader(trace, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (++rows[0] > MAX_ROWS) throw errorTask("录制超过 500 万行工具扫描上限");
                consumer.accept(line.length() > 2 * 1024 * 1024 ? "" : line);
            }
        } catch (RuntimeException e) {
            if (e.getCause() instanceof IOException io) throw io;
            throw e;
        }
    }

    private static IOException errorTask(String message) { return new IOException(message); }

    private static JsonObject parse(String line) {
        try {
            JsonElement element = JsonParser.parseString(line);
            return element.isJsonObject() ? element.getAsJsonObject() : null;
        } catch (RuntimeException | StackOverflowError e) { return null; }
    }

    private static JsonObject object(JsonObject row, String key) {
        JsonElement value = row.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }
    private static String string(JsonObject row, String key) {
        JsonElement value = row.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }
    private static long number(JsonObject row, String key, long fallback) {
        try {
            JsonElement value = row.get(key);
            return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()
                    ? value.getAsBigDecimal().longValueExact() : fallback;
        } catch (RuntimeException e) { return fallback; }
    }
    private static String textOf(JsonElement value) {
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) return value.getAsString();
        if (value.isJsonObject()) {
            JsonElement plain = value.getAsJsonObject().get("plain_text");
            if (plain != null && plain.isJsonPrimitive()) return plain.getAsString();
        }
        return null;
    }
    private static JsonObject counts(Map<String, Long> map, int limit) {
        JsonObject out = new JsonObject();
        map.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(limit).forEach(entry -> out.addProperty(entry.getKey(), entry.getValue()));
        return out;
    }
    private static JsonObject error(String code, String message) {
        JsonObject out = new JsonObject();
        out.addProperty("error", code);
        out.addProperty("message", message);
        return out;
    }

    private static JsonObject tool(String name, String description, JsonObject properties) {
        JsonObject parameters = new JsonObject();
        parameters.addProperty("type", "object");
        parameters.add("properties", properties);
        List<String> required = new ArrayList<>();
        for (String key : properties.keySet()) {
            JsonObject prop = properties.getAsJsonObject(key);
            // "required" is a build-time marker only: JSON Schema requires it as an object-level string array.
            if (prop.has("required") && prop.get("required").getAsBoolean()) required.add(key);
            prop.remove("required");
        }
        if (!required.isEmpty()) {
            JsonArray requiredArray = new JsonArray();
            required.forEach(requiredArray::add);
            parameters.add("required", requiredArray);
        }
        JsonObject function = new JsonObject();
        function.addProperty("name", name);
        function.addProperty("description", description);
        function.add("parameters", parameters);
        JsonObject tool = new JsonObject();
        tool.addProperty("type", "function");
        tool.add("function", function);
        return tool;
    }
    private static JsonObject objectProps(Map<String, JsonObject> props) {
        JsonObject out = new JsonObject();
        props.forEach(out::add);
        return out;
    }
    private static JsonObject stringProp(String description) {
        JsonObject prop = new JsonObject();
        prop.addProperty("type", "string");
        prop.addProperty("description", description);
        if ("搜索关键词".equals(description)) prop.addProperty("required", true);
        return prop;
    }
    private static JsonObject numberProp(String description) {
        JsonObject prop = new JsonObject();
        prop.addProperty("type", "number");
        prop.addProperty("description", description);
        return prop;
    }
}
