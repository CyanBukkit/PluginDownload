package com.cyanbukkit.observer.analysis;

import com.cyanbukkit.observer.recording.LocalCapturePolicy;
import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** Bounded readable interaction evidence, separate from the strict research/prediction projection. */
public final class MenuInteractionTimeline {
    private static final Gson JSON = new Gson();
    private static final int MAX_FLOWS = 64, MAX_STEPS = 48, MAX_FLOW_BYTES = 32 * 1024;
    private static final int MAX_LOCAL_BYTES = 1024 * 1024;
    private static final Pattern EMAIL = Pattern.compile("(?i)[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}");
    private static final Pattern URL = Pattern.compile("(?i)(?:https?://|www\\.)\\S+");
    private static final Pattern KEY = Pattern.compile("(?i)\\b(?:sk-[a-z0-9_-]{8,}|[a-z0-9_+/=-]{48,})");
    private static final Pattern FORMATTING = Pattern.compile("§[0-9a-fk-orx]", Pattern.CASE_INSENSITIVE);
    private final Deque<Flow> flows = new ArrayDeque<>();
    private final Map<Integer, Flow> active = new HashMap<>();
    private final Deque<JsonObject> recent = new ArrayDeque<>();
    private long opened, relevant, sequence;
    private int localBytes, omittedFlows;

    private static final class Flow {
        final String id, session;
        final int sync, containerSlots;
        final List<JsonObject> steps = new ArrayList<>();
        final Map<Integer, JsonObject> slots = new TreeMap<>();
        String title, screen;
        int bytes, omittedSteps;
        boolean contentsSeen, sessionComplete;
        int observedSteps;
        Flow(String id, String session, int sync, String screen, String title) {
            this.id = id; this.session = session; this.sync = sync; this.screen = screen;
            this.title = title;
            this.containerSlots = screen.matches("minecraft:generic_9x[1-6]")
                    ? (screen.charAt(screen.length() - 1) - '0') * 9 : screen.equals("minecraft:generic_3x3") ? 9 : -1;
        }
    }

    public void accept(String session, long seq, long elapsed, int line, String kind, JsonObject raw) {
        String ref = session + ":e" + line;
        if (kind.equals("semantic_action")) {
            String action = TraceParser.string(raw, "action", "unknown");
            if (!Set.of("use_item", "use_block", "use_entity", "interact_entity", "click_slot").contains(action)) return;
            JsonObject context = TraceParser.object(raw, "context");
            JsonObject step = step(ref, seq, elapsed, "player_intent", action, "client_intent");
            JsonObject fields = TraceParser.sanitizeContext(context);
            for (String hand : List.of("main_hand", "off_hand", "clicked_stack"))
                if (context.has(hand)) fields.add(hand, stack(context.get(hand)));
            step.add("fields", fields);
            relevant++;
            int sync = (int) TraceParser.integer(context, "sync_id", -1);
            Flow flow = active.get(sync);
            if (action.equals("click_slot") && flow != null && flow.session.equals(session)) {
                int index = (int) TraceParser.integer(context, "slot", -1);
                if (flow.slots.containsKey(index)) fields.add("clicked_stack", flow.slots.get(index).deepCopy());
                add(flow, step);
            }
            remember(session, step);
            return;
        }
        if (!kind.equals("packet")) {
            if (kind.equals("session_end")) {
                for (Flow flow : flows) if (flow.session.equals(session)) flow.sessionComplete = true;
                active.values().forEach(flow -> flow.slots.clear()); active.clear(); recent.clear();
            }
            return;
        }
        String id = TraceParser.string(raw, "packet_id", ""), direction = TraceParser.string(raw, "direction", "");
        int sync = (int) TraceParser.integer(raw, "sync_id", -1);
        if (direction.equals("C2S") && Set.of("minecraft:use_item", "minecraft:use_item_on", "minecraft:player_interact_item",
                "minecraft:player_interact_block", "minecraft:player_interact_entity", "minecraft:interact").contains(id)) {
            JsonObject event = step(ref, seq, elapsed, "outbound_attempt", id, "client_write_attempt");
            event.add("fields", TraceParser.sanitizeContext(raw));
            remember(session, event); relevant++;
            return;
        }
        if (direction.equals("S2C") && id.equals("minecraft:open_screen")) {
            Flow previous = active.remove(sync);
            if (previous != null) {
                add(previous, step(ref, seq, elapsed, "superseded", "reused_sync_id", "observed_new_open"));
                previous.slots.clear();
            }
            // A new screen supersedes the prior active menu without proving a server-close packet.
            for (Flow old : new ArrayList<>(active.values())) {
                add(old, step(ref, seq, elapsed, "superseded", "new_menu_opened", "observed_new_open_not_close_confirmation"));
                old.slots.clear();
            }
            active.clear();
            String screen = TraceParser.string(raw, "screen_type", "unknown");
            if (!screen.matches("minecraft:[a-z0-9_]{1,64}")) screen = "unknown";
            JsonObject event = step(ref, seq, elapsed, "menu_open", id, "decoded_S2C");
            JsonObject fields = new JsonObject(); fields.addProperty("sync_id", sync); fields.addProperty("screen_type", screen);
            if (raw.has("title")) fields.addProperty("title", text(TraceParser.string(raw, "title", ""), 192));
            else fields.addProperty("title_missing", true);
            event.add("fields", fields);
            Flow flow = new Flow("menu-" + ++sequence, session, sync, screen,
                    TraceParser.string(fields, "title", ""));
            opened++; relevant++;
            for (JsonObject recentStep : recent) {
                if (!session.equals(TraceParser.string(recentStep, "session_id", ""))) continue;
                long prior = TraceParser.integer(recentStep, "elapsed_ns", -1);
                if (prior >= 0 && elapsed >= prior && elapsed - prior <= 5_000_000_000L) {
                    JsonObject candidate = recentStep.deepCopy(); candidate.remove("session_id");
                    candidate.addProperty("association", "preceding_5s_candidate_not_proven_cause"); add(flow, candidate);
                }
            }
            add(flow, event); flows.addLast(flow); active.put(sync, flow); trim();
            while (active.size() > 8) active.remove(active.keySet().iterator().next());
            return;
        }
        Flow flow = active.get(sync);
        if (flow == null || !flow.session.equals(session)) return;
        if (direction.equals("S2C") && Set.of("minecraft:container_set_content", "minecraft:inventory").contains(id)) {
            JsonObject event = step(ref, seq, elapsed, "menu_contents", id, "decoded_S2C");
            JsonObject fields = new JsonObject(); copyNumber(raw, fields, "revision");
            JsonElement source = raw.get("stacks");
            JsonArray contents = new JsonArray(), empty = new JsonArray();
            flow.slots.clear();
            int recorded = source != null && source.isJsonArray() ? source.getAsJsonArray().size() : 0;
            int expected = (int) TraceParser.integer(raw, "slot_count", recorded);
            int menuCount = flow.containerSlots >= 0 ? flow.containerSlots : Math.max(0, expected - 36);
            if (menuCount == 0 && flow.containerSlots < 0) menuCount = expected;
            int retained = Math.min(256, recorded);
            for (int i = 0; i < retained; i++) {
                JsonObject item = stack(source.getAsJsonArray().get(i));
                flow.slots.put(i, item);
                if (i >= menuCount) continue;
                if (TraceParser.integer(item, "count", -1) == 0) empty.add(i);
                else { JsonObject slot = new JsonObject(); slot.addProperty("slot", i); slot.add("stack", item); contents.add(slot); }
            }
            fields.addProperty("recorded_total_slots", recorded); fields.addProperty("expected_total_slots", expected);
            fields.addProperty("container_slot_count", menuCount);
            fields.addProperty("player_inventory_slots_excluded", Math.max(0, retained - menuCount));
            fields.addProperty("container_boundary", flow.containerSlots >= 0 ? "screen_type_known" : "total_minus_36_estimate_verify");
            fields.addProperty("contents_missing_or_truncated", retained < expected || recorded < menuCount);
            fields.add("nonempty_slots", contents); fields.add("empty_slots", empty);
            if (raw.has("cursor")) fields.add("cursor", stack(raw.get("cursor")));
            event.add("fields", fields); flow.contentsSeen = true; relevant++; add(flow, event);
        } else if (direction.equals("S2C") && Set.of("minecraft:container_set_slot", "minecraft:screen_handler_slot_update").contains(id)) {
            int slot = (int) TraceParser.integer(raw, "slot", -1);
            if (slot < 0 || slot >= 256) return;
            JsonObject after = stack(raw.get("stack"));
            JsonObject before = flow.slots.put(slot, after);
            if (flow.containerSlots >= 0 && slot >= flow.containerSlots) return;
            JsonObject event = step(ref, seq, elapsed, "slot_update", id, "decoded_S2C");
            JsonObject fields = new JsonObject(); fields.addProperty("slot", slot); copyNumber(raw, fields, "revision");
            fields.add("before", before == null ? JsonNull.INSTANCE : before); fields.add("after", after);
            fields.addProperty("same_as_previous", after.equals(before)); event.add("fields", fields); relevant++; add(flow, event);
        } else if (direction.equals("C2S") && Set.of("minecraft:container_click", "minecraft:click_slot").contains(id)) {
            JsonObject event = step(ref, seq, elapsed, "outbound_click", id, "client_write_attempt");
            JsonObject fields = TraceParser.sanitizeContext(raw);
            int slot = (int) TraceParser.integer(raw, "slot", -1);
            if (flow.slots.containsKey(slot)) fields.add("clicked_stack", flow.slots.get(slot).deepCopy());
            event.add("fields", fields); relevant++; add(flow, event);
        } else if (Set.of("minecraft:container_close", "minecraft:close_screen", "minecraft:close_handled_screen").contains(id)) {
            add(flow, step(ref, seq, elapsed, direction.equals("C2S") ? "close_request" : "server_close", id,
                    direction.equals("C2S") ? "client_write_attempt_not_confirmation" : "decoded_S2C"));
            relevant++;
            if (direction.equals("S2C")) { active.remove(sync); flow.slots.clear(); }
        }
    }

    private void remember(String session, JsonObject step) {
        step.addProperty("session_id", session); recent.addLast(step);
        while (recent.size() > 8) recent.removeFirst();
    }
    private JsonObject step(String ref, long seq, long time, String type, String label, String source) {
        JsonObject out = new JsonObject(); out.addProperty("evidence_id", ref); out.addProperty("sequence", seq);
        out.addProperty("elapsed_ns", time); if (time >= 0) out.addProperty("t_ms", time / 1_000_000);
        out.addProperty("step", type); out.addProperty("label", label); out.addProperty("source", source); return out;
    }
    private void add(Flow flow, JsonObject step) {
        step.addProperty("flow_step_index", ++flow.observedSteps);
        int size = bytes(step);
        if (size > MAX_FLOW_BYTES - flow.bytes) { reduceLore(step); size = bytes(step); }
        if (size > MAX_FLOW_BYTES - flow.bytes) { reduceSlotDetails(step); size = bytes(step); }
        if (flow.steps.size() >= MAX_STEPS || size > MAX_FLOW_BYTES - flow.bytes) { flow.omittedSteps++; return; }
        flow.steps.add(step); flow.bytes += size; localBytes += size;
        trim();
    }
    private void trim() {
        while (flows.size() > MAX_FLOWS || localBytes > MAX_LOCAL_BYTES && flows.size() > 1) {
            Flow removed = flows.removeFirst(); localBytes -= removed.bytes; omittedFlows++;
            active.values().removeIf(value -> value == removed);
            removed.slots.clear();
        }
    }
    public JsonObject snapshot() {
        JsonObject out = new JsonObject(); out.addProperty("schema", "menu-interaction-timeline-v1");
        out.addProperty("scope", "readable_UI_projection_not_recovered_server_code");
        out.addProperty("menu_open_count", opened); out.addProperty("relevant_records", relevant);
        out.addProperty("omitted_menu_flows", omittedFlows);
        out.addProperty("association_policy", "Original file sequence, evidence_id, elapsed_ns and derived t_ms retained; never renumbered to hide gaps. Same sync ID groups menu lifecycle; preceding 5s actions are candidates, not causal proof.");
        out.addProperty("ordering_policy", "Steps remain in file order. Preserve time regressions/cross-thread ordering rather than sort or invent delays. flow_step_index gaps indicate omitted steps. t_ms is elapsed_ns/1000000, not wall-clock time.");
        JsonArray rows = new JsonArray();
        for (Flow flow : flows) {
            JsonObject row = new JsonObject(); row.addProperty("flow_id", flow.id); row.addProperty("session_id", flow.session);
            row.addProperty("sync_id", flow.sync); row.addProperty("screen_type", flow.screen); row.addProperty("title", flow.title);
            row.addProperty("contents_packet_seen", flow.contentsSeen); row.addProperty("omitted_steps", flow.omittedSteps);
            row.addProperty("session_complete", flow.sessionComplete);
            row.add("steps", JSON.toJsonTree(flow.steps)); rows.add(row);
        }
        out.add("flows", rows); return out;
    }

    public static String aiSummary(JsonObject local, boolean includeText) {
        JsonObject out = new JsonObject(); out.addProperty("schema", "menu-interaction-evidence-v1");
        out.addProperty("analysis_goal", "Specific right-click -> outbound attempt -> received menu title/content -> click -> update/close. Not generic gameplay/packet coverage report.");
        out.addProperty("menu_text_authorized", includeText);
        out.addProperty("privacy", includeText ? "Limited redacted menu title/item name/Lore allowed. No chat, host, raw identities, NBT/components. Plain names in UI are not guaranteed anonymous."
                : "Readable text upload disabled. Only menu structure/item IDs/counts; title/name/Lore omitted.");
        out.addProperty("association", "Preceding actions are time-window candidates only. Preserve evidence_id, original sequence, elapsed_ns, t_ms and flow_step_index; gaps denote omitted steps. Do not reorder non-monotonic times or invent delays/hidden handlers.");
        for (String key : List.of("menu_open_count", "relevant_records", "omitted_menu_flows")) out.add(key, local.get(key));
        JsonArray source = local.getAsJsonArray("flows"), selected = new JsonArray(); out.add("flows", selected);
        int includedSteps = 0, omittedSteps = 0;
        // Prefer recent concrete interactions; retain their steps in original linear order.
        for (int i = source.size() - 1; i >= 0 && selected.size() < 8; i--) {
            JsonObject original = source.get(i).getAsJsonObject();
            if (!original.get("session_complete").getAsBoolean()) continue;
            JsonObject row = original.deepCopy();
            if (!includeText) row.remove("title");
            JsonArray steps = new JsonArray(); row.add("steps", steps); selected.add(row);
            int retained = 0;
            for (JsonElement value : original.getAsJsonArray("steps")) {
                JsonObject step = value.getAsJsonObject().deepCopy(); projectText(step, includeText, 0);
                steps.add(step);
                if (bytes(out) > 15 * 1024) {
                    // Preserve the packet/time and visible item IDs/name list before dropping the whole step.
                    reduceLore(step);
                    if (bytes(out) > 15 * 1024) reduceSlotDetails(step);
                    if (bytes(out) > 15 * 1024) { steps.remove(steps.size() - 1); omittedSteps++; continue; }
                }
                retained++;
            }
            if (retained == 0) { selected.remove(selected.size() - 1); continue; }
            row.addProperty("ai_retained_steps", retained);
            row.addProperty("ai_omitted_steps", original.getAsJsonArray("steps").size() - retained);
            includedSteps += retained;
        }
        List<JsonElement> reverse = new ArrayList<>(); selected.forEach(reverse::add); Collections.reverse(reverse);
        JsonArray ordered = new JsonArray(); reverse.forEach(ordered::add); out.add("flows", ordered);
        out.addProperty("retained_flows", ordered.size()); out.addProperty("omitted_local_flows", source.size() - ordered.size());
        out.addProperty("retained_steps", includedSteps); out.addProperty("budget_omitted_steps", omittedSteps);
        out.addProperty("limitations", "Only retained menu flows; player inventory separated where known. Contents/steps/text may be bounded. No proof of hidden plugin causality or equivalence. No broad coverage report requested.");
        if (bytes(out) > AnalysisPipeline.AI_MAX_BYTES) throw new IllegalStateException("Interaction summary exceeds budget");
        return JSON.toJson(out);
    }
    private static void projectText(JsonElement element, boolean include, int depth) {
        if (depth > 12) return;
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            if (!include) for (String key : List.of("title", "display_name", "lore")) obj.remove(key);
            for (var entry : obj.entrySet()) projectText(entry.getValue(), include, depth + 1);
        } else if (element.isJsonArray()) for (JsonElement value : element.getAsJsonArray()) projectText(value, include, depth + 1);
    }
    private static void reduceLore(JsonObject step) {
        JsonObject fields = TraceParser.object(step, "fields");
        JsonElement slots = fields.get("nonempty_slots");
        if (slots != null && slots.isJsonArray()) {
            for (JsonElement slot : slots.getAsJsonArray()) {
                JsonObject item = TraceParser.object(slot.getAsJsonObject(), "stack");
                if (item.has("lore")) { item.remove("lore"); item.addProperty("lore_omitted_for_budget", true); }
            }
        }
    }
    private static void reduceSlotDetails(JsonObject step) {
        JsonObject fields = TraceParser.object(step, "fields");
        JsonElement source = fields.get("nonempty_slots");
        if (source != null && source.isJsonArray()) {
            JsonArray slots = source.getAsJsonArray();
            int original = slots.size();
            while (slots.size() > 8) slots.remove(slots.size() - 1);
            fields.addProperty("nonempty_slots_omitted_for_budget", original - slots.size());
            fields.addProperty("slot_details_truncated_for_budget", true);
        }
    }
    private static JsonObject stack(JsonElement element) {
        JsonObject raw = element != null && element.isJsonObject() ? element.getAsJsonObject() : new JsonObject();
        JsonObject out = new JsonObject(); String item = TraceParser.string(raw, "item", "unknown_item");
        out.addProperty("item", item.matches("minecraft:[a-z0-9_./-]{1,96}") ? item : "unknown_item");
        copyNumber(raw, out, "count");
        if (raw.has("display_name")) out.addProperty("display_name", text(TraceParser.string(raw, "display_name", ""), 128));
        JsonElement source = raw.get("lore");
        if (source != null && source.isJsonArray()) {
            JsonArray lore = new JsonArray(); int seen = 0;
            for (JsonElement line : source.getAsJsonArray()) {
                if (++seen > 6) break;
                if (line.isJsonPrimitive() && line.getAsJsonPrimitive().isString()) lore.add(text(line.getAsString(), 128));
            }
            out.add("lore", lore); out.addProperty("lore_truncated", source.getAsJsonArray().size() > lore.size());
        }
        if (raw.has("truncated")) out.addProperty("local_detail_truncated", raw.get("truncated").equals(new JsonPrimitive(true)));
        out.addProperty("readable_text_missing", !raw.has("display_name"));
        return out;
    }
    private static String text(String value, int limit) {
        String safe = LocalCapturePolicy.text(value, limit + 256).text();
        safe = FORMATTING.matcher(safe).replaceAll("");
        safe = EMAIL.matcher(safe).replaceAll("[redacted_email]"); safe = URL.matcher(safe).replaceAll("[redacted_url]");
        safe = KEY.matcher(safe).replaceAll("[redacted_token]");
        safe = safe.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
        return LocalCapturePolicy.text(safe, limit).text();
    }
    private static void copyNumber(JsonObject raw, JsonObject out, String key) {
        long value = TraceParser.integer(raw, key, Long.MIN_VALUE);
        if (value != Long.MIN_VALUE && Math.abs((double)value) <= 1_000_000_000_000L) out.addProperty(key, value);
    }
    private static int bytes(JsonElement value) { return JSON.toJson(value).getBytes(StandardCharsets.UTF_8).length; }
}
