package com.cyanbukkit.observer.generation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraceQueryToolsTest {
    @TempDir Path dir;

    private Path trace() throws Exception {
        List<String> lines = List.of(
                "{\"seq\":1,\"kind\":\"packet\",\"elapsed_ns\":1000000,\"fields\":{\"direction\":\"S2C\",\"packet_id\":\"minecraft:set_objective\",\"objective_mode\":\"create\",\"objective\":\"bw_sidebar\",\"display_name\":{\"plain_text\":\"起床战争\"},\"render_type\":\"integer\"}}",
                "{\"seq\":2,\"kind\":\"packet\",\"elapsed_ns\":2000000,\"fields\":{\"direction\":\"S2C\",\"packet_id\":\"minecraft:set_display_objective\",\"display_slot\":\"sidebar\",\"objective\":\"bw_sidebar\"}}",
                "{\"seq\":3,\"kind\":\"packet\",\"elapsed_ns\":3000000,\"fields\":{\"direction\":\"S2C\",\"packet_id\":\"minecraft:set_score\",\"score_holder\":\"红队床\",\"objective\":\"bw_sidebar\",\"score_value\":1}}",
                "{\"seq\":4,\"kind\":\"packet\",\"elapsed_ns\":4000000,\"fields\":{\"direction\":\"S2C\",\"packet_id\":\"minecraft:boss_event\",\"bossbar_action\":\"add\",\"bossbar_id\":\"11111111-1111-1111-1111-111111111111\",\"progress\":0.5,\"color\":\"red\",\"style\":\"progress\",\"name_text\":{\"plain_text\":\"游戏开始\"}}}",
                "{\"seq\":5,\"kind\":\"packet\",\"elapsed_ns\":5000000,\"fields\":{\"direction\":\"S2C\",\"packet_id\":\"minecraft:system_chat\",\"overlay\":false,\"message_text\":{\"plain_text\":\"保护你的床！\"}}}",
                "{\"seq\":6,\"kind\":\"packet\",\"elapsed_ns\":6000000,\"fields\":{\"direction\":\"C2S\",\"packet_id\":\"minecraft:use_item_on\",\"x\":1,\"y\":64,\"z\":2}}",
                "{\"seq\":7,\"kind\":\"menu_snapshot\",\"elapsed_ns\":7000000,\"fields\":{\"title\":\"商店\"}}"
        );
        Path path = dir.resolve("trace.jsonl");
        Files.write(path, String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
        return path;
    }

    @Test void overviewCountsPacketsAndKinds() throws Exception {
        TraceQueryTools tools = new TraceQueryTools(trace(), true);
        JsonObject overview = JsonParser.parseString(tools.execute("trace_overview", "{}")).getAsJsonObject();
        assertEquals(7, overview.get("total_records").getAsInt());
        assertEquals(6, overview.get("span_ms").getAsLong());
        assertTrue(overview.getAsJsonObject("top_packets").has("S2C:minecraft:set_score"));
        assertTrue(overview.getAsJsonObject("kinds").has("menu_snapshot"));
    }

    @Test void queryEventsFiltersByPacketAndDirection() throws Exception {
        TraceQueryTools tools = new TraceQueryTools(trace(), true);
        JsonObject result = JsonParser.parseString(tools.execute("query_events",
                "{\"packet_id\":\"objective\",\"direction\":\"S2C\",\"limit\":10}")).getAsJsonObject();
        assertEquals(2, result.get("count").getAsInt());
        assertFalse(result.get("truncated").getAsBoolean());
    }

    @Test void searchTextFindsAuthorizedText() throws Exception {
        TraceQueryTools tools = new TraceQueryTools(trace(), true);
        JsonObject result = JsonParser.parseString(tools.execute("search_text", "{\"keyword\":\"床\"}")).getAsJsonObject();
        assertTrue(result.get("count").getAsInt() >= 2);
    }

    @Test void searchTextBlockedWithoutAuthorization() throws Exception {
        TraceQueryTools tools = new TraceQueryTools(trace(), false);
        JsonObject result = JsonParser.parseString(tools.execute("search_text", "{\"keyword\":\"床\"}")).getAsJsonObject();
        assertEquals("text_not_authorized", result.get("error").getAsString());
    }

    @Test void queryEventsHidesTextFieldsWithoutAuthorization() throws Exception {
        TraceQueryTools tools = new TraceQueryTools(trace(), false);
        JsonObject result = JsonParser.parseString(tools.execute("query_events",
                "{\"packet_id\":\"set_score\",\"limit\":5}")).getAsJsonObject();
        JsonObject fields = result.getAsJsonArray("events").get(0).getAsJsonObject().getAsJsonObject("fields");
        assertFalse(fields.has("score_holder"));
        assertTrue(fields.has("score_value"));
    }

    @Test void scoreboardViewRebuildsState() throws Exception {
        TraceQueryTools tools = new TraceQueryTools(trace(), true);
        JsonObject view = JsonParser.parseString(tools.execute("scoreboard_view", "{}")).getAsJsonObject();
        assertTrue(view.getAsJsonObject("objectives").has("bw_sidebar"));
        assertEquals("bw_sidebar", view.getAsJsonObject("display_slots").get("sidebar").getAsString());
        assertEquals(1, view.getAsJsonObject("scores").get("红队床 @ bw_sidebar").getAsInt());
    }

    @Test void bossbarViewRebuildsState() throws Exception {
        TraceQueryTools tools = new TraceQueryTools(trace(), true);
        JsonObject view = JsonParser.parseString(tools.execute("bossbar_view", "{}")).getAsJsonObject();
        assertEquals(1, view.get("count").getAsInt());
        JsonObject bar = view.getAsJsonArray("bossbars").get(0).getAsJsonObject();
        assertEquals("游戏开始", bar.get("name").getAsString());
        assertEquals(0.5, bar.get("progress").getAsDouble(), 0.001);
    }

    @Test void chatLogReturnsRecentMessages() throws Exception {
        TraceQueryTools tools = new TraceQueryTools(trace(), true);
        JsonObject log = JsonParser.parseString(tools.execute("chat_log", "{\"limit\":10}")).getAsJsonObject();
        assertEquals(1, log.getAsJsonArray("messages").size());
        assertEquals("保护你的床！", log.getAsJsonArray("messages").get(0).getAsJsonObject().get("text").getAsString());
    }

    @Test void toolSchemasAreDraft202012Clean() throws Exception {
        TraceQueryTools tools = new TraceQueryTools(trace(), true);
        for (var element : tools.definitions()) {
            JsonObject function = element.getAsJsonObject().getAsJsonObject("function");
            JsonObject parameters = function.getAsJsonObject("parameters");
            for (var entry : parameters.getAsJsonObject("properties").entrySet())
                assertFalse(entry.getValue().getAsJsonObject().has("required"),
                        "property-level required is invalid JSON Schema: " + function.get("name").getAsString());
            if (parameters.has("required"))
                for (var item : parameters.getAsJsonArray("required"))
                    assertTrue(item.isJsonPrimitive() && item.getAsJsonPrimitive().isString());
        }
        JsonObject search = null;
        for (var element : tools.definitions()) {
            JsonObject function = element.getAsJsonObject().getAsJsonObject("function");
            if ("search_text".equals(function.get("name").getAsString())) search = function;
        }
        assertEquals("keyword", search.getAsJsonObject("parameters").getAsJsonArray("required")
                .get(0).getAsString());
    }

    @Test void unknownToolReturnsError() throws Exception {
        TraceQueryTools tools = new TraceQueryTools(trace(), true);
        JsonObject result = JsonParser.parseString(tools.execute("nope", "{}")).getAsJsonObject();
        assertEquals("unknown_tool", result.get("error").getAsString());
    }
}
