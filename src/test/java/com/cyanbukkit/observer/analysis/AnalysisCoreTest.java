package com.cyanbukkit.observer.analysis;

import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static com.cyanbukkit.observer.analysis.TraceData.*;
import static com.cyanbukkit.observer.analysis.EvidenceAnalyzer.*;

/** All fixtures here are SYNTHETIC, including recorder-format examples; no real measurements. */
class AnalysisCoreTest {
    @TempDir Path directory;
    private static final Gson GSON = new Gson();

    @Test void syntheticLocalReportsSurviveOptionalAiAggregateBudgetRefusal() throws Exception {
        List<String> rows = new ArrayList<>();
        String session = "synthetic-summary-budget";
        rows.add(row(session, 1, 0, "session_start", Map.of()));
        for (int i = 0; i < 230; i++) rows.add(row(session, i + 2, (i + 1) * 1_000_000L, "packet",
                Map.of("direction", "S2C", "packet_id", "untrusted-unknown-" + i)));
        rows.add(end(session, 1_000_000_000L));
        Path trace = write("synthetic-summary-budget.jsonl", rows);
        var result = AnalysisPipeline.analyze(trace, directory.resolve("summary-budget-output"));
        assertTrue(Files.isRegularFile(result.reportFile));
        assertTrue(Files.isRegularFile(result.evidenceFile));
        assertTrue(Files.isRegularFile(result.modelFile));
        String disk = Files.readString(result.reportFile.getParent().resolve("ai-summary.json"));
        assertTrue(disk.getBytes(StandardCharsets.UTF_8).length <= 16 * 1024);
        if (result.evidenceForAi.isEmpty()) assertTrue(disk.contains("AI_SUMMARY_UNAVAILABLE"));
        else assertEquals(result.evidenceForAi, disk);
        assertFalse(disk.contains("untrusted-unknown-"));
    }

    @Test void syntheticNonUniqueABEquivalentAndUnseenACRepetitionMustAbstain() throws Exception {
        Session a1 = parse(synthetic("A-train-one", 3, 1200, false, "diamond"));
        Session a2 = parse(synthetic("A-train-two", 18, 1400, false, "diamond"));
        Session b = parse(synthetic("B-equivalent", 99, 1600, false, "diamond"));
        Session c = parse(synthetic("C-unseen-repetition", 11, 1700, true, "diamond"));
        BehaviorModel model = BehaviorModel.train(List.of(a1, a2), Config.defaults());
        HeldOutEvaluator.Metrics equivalent = new HeldOutEvaluator().evaluate(model, List.of(b));
        assertEquals(2, equivalent.totalActions()); assertEquals(1.0, equivalent.bcr());
        // A and C share the trained prefix, but C's third action is not in that domain.
        HeldOutEvaluator.Metrics unseen = new HeldOutEvaluator().evaluate(model, List.of(c));
        assertEquals(3, unseen.totalActions()); assertEquals(2, unseen.matchedOutputs()); assertEquals(1, unseen.abstentions());
        assertEquals(0.0, unseen.bcr()); assertEquals(0.0, unseen.sessionBcr());
        assertEquals(1, unseen.totalSessions()); assertEquals(0, unseen.matchedSessions());
        assertEquals(2.0 / 3.0, unseen.actionOutputMatch());
        assertTrue(unseen.examples().getLast().reason().contains("OUTSIDE_OBSERVED"));
        assertTrue(model.frozen().domain().contains("no extrapolation"));
    }

    @Test void syntheticConflictRefusesRatherThanChoosingMajority() throws Exception {
        Session first = parse(synthetic("conflict-one", 2, 1200, false, "diamond"));
        Session second = parse(synthetic("conflict-two", 9, 1500, false, "stone"));
        BehaviorModel model = BehaviorModel.train(List.of(first, second), Config.defaults());
        var examples = new EvidenceAnalyzer().associate(first, Config.defaults()).actions();
        var runtime = model.newRuntime();
        assertFalse(runtime.predict(examples.get(0).action().action(), examples.get(0).inputContext()).abstained());
        var conflict = runtime.predict(examples.get(1).action().action(), examples.get(1).inputContext());
        assertTrue(conflict.abstained()); assertEquals("CONFLICTING_OBSERVABLE_OUTPUTS", conflict.reason());
        assertTrue(conflict.outputs().isEmpty()); assertFalse(conflict.evidenceRefs().isEmpty());
    }

    @Test void syntheticMultipleActionsAmbiguityUnmatchedAndUnknownTimingRemainVisible() throws Exception {
        List<String> rows = new ArrayList<>(); rows.add(row("amb", 1, 0, "session_start", Map.of()));
        rows.add(row("amb", 2, 1_000_000_000L, "semantic_action", Map.of("action", "use_item", "context", Map.of())));
        rows.add(row("amb", 3, 1_100_000_000L, "semantic_action", Map.of("action", "use_item", "context", Map.of())));
        rows.add(row("amb", 4, 1_150_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:open_screen", "sync_id", 1, "screen_type", "minecraft:generic_9x3")));
        rows.add(row("amb", 5, 3_000_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:set_health", "health", 20)));
        rows.add(row("amb", 6, -1, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:set_health", "health", 19)));
        rows.add(end("amb", 4_000_000_000L));
        Session session = parse(write("synthetic-ambiguous.jsonl", rows));
        Association association = new EvidenceAnalyzer().associate(session, Config.defaults());
        assertTrue(association.links().stream().anyMatch(l -> l.status().equals("AMBIGUOUS") && l.actionIds().size() == 2));
        assertTrue(association.links().stream().anyMatch(l -> l.status().startsWith("UNMATCHED")));
        assertTrue(association.links().stream().anyMatch(l -> l.status().equals("UNKNOWN_TIMING")));
        assertTrue(association.actions().stream().allMatch(a -> a.issues().contains("ambiguous_temporal_association")));
        assertFalse(session.usableForModel());
    }

    @Test void syntheticFrozenRuntimeIndependentOfTraceAndHashDetectsModification() throws Exception {
        Session one = parse(synthetic("freeze-one", 1, 1200, false, "diamond"));
        Session two = parse(synthetic("freeze-two", 8, 1500, false, "diamond"));
        BehaviorModel model = BehaviorModel.train(List.of(one, two), Config.defaults());
        Path frozen = directory.resolve("model.json"); model.save(frozen);
        BehaviorModel loaded = BehaviorModel.load(frozen);
        assertEquals(model.hash(), loaded.hash());
        var examples = new EvidenceAnalyzer().associate(one, Config.defaults()).actions();
        var runtime = loaded.newRuntime();
        assertFalse(runtime.predict("use_item", examples.get(0).inputContext()).abstained());
        assertFalse(runtime.predict("click_slot", examples.get(1).inputContext()).abstained());
        assertTrue(runtime.predict("click_slot", examples.get(1).inputContext()).abstained());
        assertTrue(runtime.predict("use_item", examples.get(0).inputContext()).abstained());
        runtime.reset(); assertFalse(runtime.predict("use_item", examples.get(0).inputContext()).abstained());
        JsonObject altered = JsonParser.parseString(model.toJson()).getAsJsonObject(); altered.addProperty("sha256", "0");
        assertThrows(IllegalArgumentException.class, () -> BehaviorModel.fromJson(altered.toString()));
    }

    @Test void syntheticSingleSessionNoFakeHoldoutAndStrictWhitelistAgainstMaliciousJson() throws Exception {
        String session = "123e4567-e89b-12d3-a456-426614174000";
        List<String> rows = new ArrayList<>(); rows.add(row(session, 1, 0, "session_start", Map.of("auth", "SENSITIVE_TOKEN")));
        rows.add(row(session, 2, 1_000_000_000L, "semantic_action", Map.of("id", "SENSITIVE_ID", "action", "use_item", "context", Map.of("hand", "MAIN_HAND", "role", "allowed", "chat", "SENSITIVE_CHAT", "nbt", "SENSITIVE_NBT", "main_hand", Map.of("item", "minecraft:compass", "count", 1, "secret", "SENSITIVE_SECRET")))));
        rows.add(row(session, 3, 1_100_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "SENSITIVE_PACKET", "text", "SENSITIVE_TEXT", "stack", Map.of("item", "SENSITIVE_ITEM", "count", 1, "nbt", "SENSITIVE_NBT"))));
        rows.add(row(session, 4, 1_200_000_000L, "server_truth", Map.of("causal_event", "SENSITIVE_SERVER_TRUTH")));
        rows.add(end(session, 3_000_000_000L));
        Path trace = write("synthetic-hostile.jsonl", rows);
        AnalysisPipeline.Result result = AnalysisPipeline.analyze(trace, directory.resolve("out"));
        String evidence = Files.readString(result.evidenceFile);
        assertFalse(evidence.contains("SENSITIVE")); assertFalse(evidence.contains(session));
        assertTrue(evidence.contains("minecraft:compass"));
        assertTrue(JsonParser.parseString(result.evidenceForAi).isJsonObject());
        assertTrue(result.evidenceForAi.getBytes(StandardCharsets.UTF_8).length <= 96 * 1024);
        JsonObject report = JsonParser.parseString(Files.readString(result.reportFile)).getAsJsonObject();
        JsonObject heldout = report.getAsJsonObject("held_out");
        assertEquals(0, heldout.get("totalActions").getAsInt()); assertTrue(heldout.get("bcr").isJsonNull());
        assertEquals(4, report.getAsJsonArray("ablations").size());
    }

    @Test void syntheticRecorderFormatRecognizesRealIdsAndServerProjectionSeparately() throws Exception {
        List<String> rows = new ArrayList<>(); rows.add(row("format", 1, 0, "session_start", Map.of()));
        rows.add(row("format", 2, 1_000_000_000L, "semantic_action", Map.of("action", "use_item", "client_tick", 20, "context", Map.of("hand", "MAIN_HAND", "sync_id", 0, "wait_ms", 0, "role", "allowed"))));
        rows.add(row("format", 3, 1_010_000_000L, "packet", Map.of("direction", "C2S", "packet_id", "minecraft:use_item", "action", "use_item", "hand", "MAIN_HAND")));
        rows.add(row("format", 4, 1_020_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:set_health", "health", 20)));
        rows.add(row("format", 5, 1_030_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:container_set_slot", "sync_id", 23, "slot", 13, "stack", Map.of("item", "minecraft:diamond", "count", 1))));
        rows.add(row("format", 6, 1_040_000_000L, "server_projection_diff", Map.of("source", "decoded_server_projection", "changes", Map.of("menu_sync", pair(null, 23), "menu_type", pair(null, "minecraft:generic_9x3"), "menu_open", pair(null, true), "slot:23:13", pair(null, Map.of("item", "minecraft:diamond", "count", 1)), "visible_entity:42", pair(null, "minecraft:item")))));
        rows.add(row("format", 7, 1_050_000_000L, "visible_state_diff", Map.of("changes", Map.of("screen_open", pair(false, true)))));
        rows.add(end("format", 3_000_000_000L));
        Session session = parse(write("synthetic-real-recorder-format.jsonl", rows));
        String all = GSON.toJson(session);
        assertTrue(all.contains("minecraft:use_item")); assertTrue(all.contains("minecraft:container_set_slot"));
        assertTrue(all.contains("slot:23:13")); assertTrue(all.contains("decoded_server_projection_not_server_truth"));
        Association association = new EvidenceAnalyzer().associate(session, Config.defaults());
        assertTrue(association.actions().getFirst().outputs().stream().anyMatch(s -> s.startsWith("server_projection_diff:")));
        assertTrue(association.actions().getFirst().outputs().stream().anyMatch(s -> s.startsWith("visible_state_diff:")));
        assertTrue(association.actions().getFirst().outputs().stream().anyMatch(s -> s.contains("slot:1:13")));
        // A future health projection is not leaked into the action's pre-state.
        assertFalse(association.actions().getFirst().inputContext().getAsJsonObject("server_pre_state").has("menu_open"));
    }

    @Test void syntheticIncompleteDroppedRightCensoredAndOverlappingSessionsRefuse() throws Exception {
        Path incomplete = write("synthetic-incomplete.jsonl", List.of(row("inc", 1, 0, "session_start", Map.of()), row("inc", 2, 1, "semantic_action", Map.of("action", "use_item"))));
        assertFalse(parse(incomplete).complete());
        assertThrows(java.io.IOException.class, () -> AnalysisPipeline.analyze(incomplete, directory.resolve("incomplete-out")));
        Session good = parse(synthetic("overlap", 2, 1200, false, "diamond"));
        BehaviorModel model = BehaviorModel.train(List.of(good), Config.defaults());
        assertThrows(IllegalArgumentException.class, () -> new HeldOutEvaluator().evaluate(model, List.of(good)));
        var invalidTrainModel = BehaviorModel.train(List.of(parse(incomplete)), Config.defaults());
        assertThrows(IllegalArgumentException.class, () -> new HeldOutEvaluator().evaluate(invalidTrainModel, List.of(parse(incomplete))));
        Session shortWindow = parse(write("synthetic-censored.jsonl", List.of(row("cut", 1, 0, "session_start", Map.of()), row("cut", 2, 1_000_000_000L, "semantic_action", Map.of("action", "use_item")), end("cut", 1_100_000_000L))));
        assertTrue(new EvidenceAnalyzer().associate(shortWindow, Config.defaults()).actions().getFirst().issues().contains("right_censored_output_window"));
    }

    @Test void syntheticUnknownOutputExcludedNotWildcardAndEmptyProjectionRefuses() throws Exception {
        List<String> rows = new ArrayList<>(); rows.add(row("unknown", 1, 0, "session_start", Map.of()));
        rows.add(row("unknown", 2, 1_000_000_000L, "semantic_action", Map.of("action", "use_item", "context", Map.of())));
        rows.add(row("unknown", 3, 1_050_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:unlisted_future_type", "text", "NEVER_EXPORT")));
        rows.add(row("unknown", 4, 1_100_000_000L, "server_projection_diff", Map.of("changes", Map.of("unlisted_private_state", pair(null, "NEVER_EXPORT")))));
        rows.add(end("unknown", 3_000_000_000L));
        Path path = write("synthetic-unknown-output.jsonl", rows);
        Association association = new EvidenceAnalyzer().associate(parse(path), Config.defaults());
        assertTrue(association.links().stream().anyMatch(l -> l.status().equals("OUTSIDE_SCOPE_UNKNOWN_PACKET_TYPE_NOT_PREDICTED")));
        assertFalse(association.actions().getFirst().outputs().stream().anyMatch(s -> s.contains("unknown_packet")));
        assertTrue(association.actions().getFirst().issues().contains("unknown_output_projection"));
        var result = AnalysisPipeline.analyze(path, directory.resolve("unknown-out"));
        var report = JsonParser.parseString(Files.readString(result.reportFile)).getAsJsonObject();
        var scope = report.getAsJsonObject("observational_scope_coverage");
        assertEquals(1, scope.get("excluded_unknown_downstream_packets").getAsInt());
        assertEquals(0.0, scope.get("packet_type_coverage").getAsDouble());
        assertFalse(Files.readString(result.evidenceFile).contains("NEVER_EXPORT"));
    }

    @Test void syntheticInsufficientSupportExplorationBudgetAndWaitAbstraction() throws Exception {
        Session one = parse(synthetic("support", 7, 1200, false, "diamond"));
        BehaviorModel model = BehaviorModel.train(List.of(one), Config.defaults());
        var example = new EvidenceAnalyzer().associate(one, Config.defaults()).actions().getFirst();
        assertTrue(model.newRuntime().predict(example.action().action(), example.inputContext()).abstained());
        var plan = new ExplorationPlanner().recommend(model, List.of(new EvidenceAnalyzer().associate(one, Config.defaults())), new ExplorationPlanner.Budget(1, 2, 2000));
        assertTrue(plan.recommendations().size() <= 1); assertTrue(plan.allocatedActions() <= 2); assertTrue(plan.allocatedWaitMs() <= 2000);
        JsonObject a = JsonParser.parseString("{\"sync_id\":5,\"wait_ms\":1100}").getAsJsonObject();
        JsonObject b = JsonParser.parseString("{\"sync_id\":25,\"wait_ms\":1900}").getAsJsonObject();
        assertEquals(BehaviorModel.contextKey(a), BehaviorModel.contextKey(b));
        b.addProperty("wait_ms", 5000); assertNotEquals(BehaviorModel.contextKey(a), BehaviorModel.contextKey(b));
    }

    @Test void syntheticLongTraceOver32MiBStreamsAllRecordsAndIncludesLateMenusWithin16KiB() throws Exception {
        Path trace = directory.resolve("synthetic-long.jsonl"); int packetCount = 150_000;
        try (var writer = Files.newBufferedWriter(trace, StandardCharsets.UTF_8)) {
            writer.write(row("long", 1, 0, "session_start", Map.of())); writer.newLine();
            for (int i = 0; i < packetCount; i++) {
                writer.write(row("long", i + 2, (long)i * 3_000_000L, "packet", Map.of("direction", i % 2 == 0 ? "S2C" : "C2S", "packet_id", "minecraft:move_entity_pos", "ignored_raw_text", "NEVER_UPLOAD".repeat(18)))); writer.newLine();
            }
            writer.write(row("long", packetCount + 2, 460_000_000_000L, "semantic_action", Map.of("action", "click_slot", "context", Map.of("slot", 13)))); writer.newLine();
            writer.write(row("long", packetCount + 3, 461_000_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:open_screen", "sync_id", 99, "screen_type", "minecraft:generic_9x3", "title", "NEVER_UPLOAD_TITLE"))); writer.newLine();
            writer.write(row("long", packetCount + 4, 462_000_000_000L, "menu_snapshot", Map.of("sync_id", 99, "screen_type", "minecraft:generic_9x3", "slot_count", 27, "occupied_slots", 4, "title", "NEVER_UPLOAD_TITLE", "slots", List.of(Map.of("name", "NEVER_UPLOAD_NAME", "lore", "NEVER_UPLOAD_LORE", "components", "NEVER_UPLOAD_COMPONENTS"))))); writer.newLine();
            writer.write(end("long", 465_000_000_000L)); writer.newLine();
        }
        assertTrue(Files.size(trace) > 32L * 1024 * 1024);
        var result = AnalysisPipeline.analyze(trace, directory.resolve("long-out"));
        var evidence = JsonParser.parseString(Files.readString(result.evidenceFile)).getAsJsonObject(); var overview = evidence.getAsJsonObject("overview");
        assertEquals(packetCount + 5, overview.get("scanned_lines").getAsInt()); assertEquals(packetCount + 5, overview.get("valid_json_records").getAsInt());
        assertEquals(packetCount + 1, overview.getAsJsonObject("record_kinds").get("packet").getAsInt());
        assertEquals(packetCount / 2, overview.getAsJsonObject("packet_type_direction_counts").get("S2C:minecraft:move_entity_pos").getAsInt());
        assertEquals(packetCount, overview.getAsJsonObject("packet_noise_counts").get("known_background_or_motion").getAsInt());
        assertEquals(1, overview.get("menu_snapshot_records").getAsInt()); assertEquals(1, overview.get("complete_session_count").getAsInt());
        assertEquals(packetCount / 2, overview.getAsJsonObject("observational_scope_coverage").get("excluded_unknown_downstream_packets").getAsInt());
        assertTrue(evidence.getAsJsonArray("segments").size() <= 128); assertTrue(evidence.getAsJsonArray("observed_facts").size() <= 512);
        assertEquals(TraceParser.sha256(trace), overview.get("raw_sha256").getAsString());
        assertEquals("NOT_FIT", JsonParser.parseString(Files.readString(result.modelFile)).getAsJsonObject().get("status").getAsString());
        assertTrue(result.evidenceForAi.getBytes(StandardCharsets.UTF_8).length <= 16 * 1024); assertFalse(result.evidenceForAi.contains("NEVER_UPLOAD")); assertFalse(Files.readString(result.evidenceFile).contains("NEVER_UPLOAD"));
        // Local overview still covers all records and retains early/late examples.
        assertTrue(evidence.getAsJsonArray("observed_facts").asList().stream().anyMatch(e -> "menu_snapshot".equals(e.getAsJsonObject().get("kind").getAsString()) && e.getAsJsonObject().get("elapsed_ns").getAsLong() == 462_000_000_000L));
        assertTrue(evidence.getAsJsonArray("observed_facts").asList().stream().anyMatch(e -> e.getAsJsonObject().get("elapsed_ns").getAsLong() < 30_000_000_000L));
        // AI receives only concrete packet-backed menu flows, not the global overview.
        JsonObject ai = JsonParser.parseString(result.evidenceForAi).getAsJsonObject();
        assertEquals("menu-interaction-evidence-v1", ai.get("schema").getAsString());
        assertFalse(ai.has("overview")); assertFalse(ai.has("observed_facts"));
        assertFalse(ai.get("menu_text_authorized").getAsBoolean());
        assertEquals(1, ai.get("menu_open_count").getAsInt());
        assertEquals(1, ai.get("retained_flows").getAsInt());
        assertEquals(0, ai.get("omitted_local_flows").getAsInt());
        JsonObject flow = ai.getAsJsonArray("flows").get(0).getAsJsonObject();
        assertEquals("menu-1", flow.get("flow_id").getAsString());
        assertEquals(99, flow.get("sync_id").getAsInt());
        assertFalse(flow.has("title"));
        assertTrue(flow.get("session_complete").getAsBoolean());
        assertFalse(flow.get("contents_packet_seen").getAsBoolean()); // A local snapshot is not an S2C contents packet.
        JsonArray steps = flow.getAsJsonArray("steps");
        assertEquals(2, steps.size()); assertEquals(2, ai.get("retained_steps").getAsInt());
        assertEquals(0, ai.get("budget_omitted_steps").getAsInt());
        JsonObject intent = steps.get(0).getAsJsonObject(), open = steps.get(1).getAsJsonObject();
        assertEquals("player_intent", intent.get("step").getAsString());
        assertEquals("click_slot", intent.get("label").getAsString());
        assertEquals("preceding_5s_candidate_not_proven_cause", intent.get("association").getAsString());
        assertStepIdentity(intent, packetCount + 2, 460_000_000_000L, packetCount + 2, 1);
        assertEquals("menu_open", open.get("step").getAsString());
        assertEquals("minecraft:open_screen", open.get("label").getAsString());
        assertEquals("minecraft:generic_9x3", open.getAsJsonObject("fields").get("screen_type").getAsString());
        assertStepIdentity(open, packetCount + 3, 461_000_000_000L, packetCount + 3, 2);
        assertEquals(result.evidenceForAi, Files.readString(result.reportFile.getParent().resolve("ai-summary.json")));
    }

    @Test void syntheticStreamingRejectedDroppedAndMissingEndRemainExplicit() throws Exception {
        List<String> rows = new ArrayList<>(); rows.add(row("dropped", 1, 0, "session_start", Map.of()));
        rows.add("{invalid-json}"); rows.add("[".repeat(25) + "0" + "]".repeat(25)); rows.add("x".repeat(TraceParser.MAX_LINE_CHARS + 1));
        rows.add(row("dropped", 2, 1, "recorder_stats", Map.of("extraction_errors", 2)));
        rows.add(GSON.toJson(Map.of("session", "dropped", "elapsed_ns", 2, "kind", "session_end", "dropped", 7)));
        rows.add(row("incomplete", 1, 0, "session_start", Map.of())); rows.add(row("incomplete", 2, 10, "semantic_action", Map.of("action", "use_item")));
        TraceParser.Scan scan = new TraceParser().scan(write("synthetic-stream-quality.jsonl", rows));
        assertEquals(3, scan.overview().get("rejected_records").getAsInt()); assertEquals(7, scan.overview().get("reported_dropped_records").getAsInt());
        assertEquals(1, scan.overview().get("complete_session_count").getAsInt()); assertEquals(1, scan.overview().get("incomplete_session_count").getAsInt());
        assertTrue(scan.parsed().sessions().getFirst().qualityIssues().containsAll(List.of("invalid_json", "rejected_record", "extraction_errors", "dropped_records")));
        assertTrue(scan.parsed().sessions().getLast().qualityIssues().contains("missing_session_end")); assertFalse(scan.parsed().sessions().getFirst().usableForModel());
        assertTrue(scan.parsed().warnings().stream().noneMatch(w -> w.contains("invalid-json")));
        Path newKinds = write("synthetic-stream-new-menu-kinds.jsonl", List.of(
                row("new", 1, 0, "session_start", Map.of()),
                row("new", 2, 1, "packet", Map.of("direction", "C2S", "packet_id", "minecraft:client_tick_end")),
                row("new", 3, 2, "menu_update", Map.of("generation", 3, "status", "awaiting_contents", "title", "LOCAL_ONLY_UPDATE")),
                row("new", 4, 3, "client_menu_diff", Map.of("generation", 3, "sync_id", 5, "title", "LOCAL_ONLY_DIFF", "changes", Map.of("title", "LOCAL_ONLY_DIFF"))), end("new", 10)));
        TraceParser.Scan newScan = new TraceParser().scan(newKinds);
        assertEquals(1, newScan.overview().getAsJsonObject("record_kinds").get("menu_update").getAsInt());
        assertEquals(1, newScan.overview().getAsJsonObject("record_kinds").get("client_menu_diff").getAsInt());
        assertEquals(1, newScan.overview().getAsJsonObject("packet_type_direction_counts").get("C2S:minecraft:client_tick_end").getAsInt());
        assertEquals(1, newScan.overview().getAsJsonObject("packet_noise_counts").get("known_background_or_motion").getAsInt());
        assertFalse(GSON.toJson(newScan).contains("LOCAL_ONLY"));
        assertTrue(newScan.parsed().sessions().getFirst().qualityIssues().contains("menu_payload_outside_prediction_scope"));
    }

    @Test void syntheticSnapshotWithoutOpenPacketDoesNotInventAiFlowAndLateLocalEvidenceSurvives() throws Exception {
        List<String> rows = new ArrayList<>(); rows.add(row("compact", 1, 0, "session_start", Map.of()));
        for (int i = 0; i < 100; i++) rows.add(row("compact", i + 2, i * 10_000_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:set_health", "health", i % 20)));
        rows.add(row("compact", 102, 1001_000_000_000L, "menu_snapshot", Map.of("sync_id", 2, "slot_count", 54, "screen_type", "minecraft:generic_9x6", "title", "KEEP_LOCAL_TITLE", "raw", "KEEP_LOCAL_RAW", "name", "KEEP_LOCAL_NAME")));
        rows.add(end("compact", 1002_000_000_000L));
        var result = AnalysisPipeline.analyze(write("synthetic-compact.jsonl", rows), directory.resolve("compact-out"));
        assertTrue(result.evidenceForAi.getBytes(StandardCharsets.UTF_8).length <= AnalysisPipeline.AI_MAX_BYTES);
        JsonObject ai = JsonParser.parseString(result.evidenceForAi).getAsJsonObject();
        assertEquals("menu-interaction-evidence-v1", ai.get("schema").getAsString());
        assertEquals(0, ai.getAsJsonArray("flows").size());
        assertEquals(0, ai.get("menu_open_count").getAsInt());
        assertEquals(0, ai.get("retained_flows").getAsInt());
        assertEquals(0, ai.get("retained_steps").getAsInt());
        assertFalse(ai.get("menu_text_authorized").getAsBoolean());
        assertFalse(ai.has("overview")); assertFalse(ai.has("segments")); assertFalse(ai.has("observed_facts"));
        assertFalse(result.evidenceForAi.contains("KEEP_LOCAL"));
        JsonObject evidence = JsonParser.parseString(Files.readString(result.evidenceFile)).getAsJsonObject();
        assertEquals(103, evidence.getAsJsonObject("overview").get("valid_json_records").getAsInt());
        assertEquals(1, evidence.getAsJsonObject("overview").get("menu_snapshot_records").getAsInt());
        assertTrue(evidence.getAsJsonArray("observed_facts").asList().stream().anyMatch(e -> "menu_snapshot".equals(e.getAsJsonObject().get("kind").getAsString()) && e.getAsJsonObject().get("elapsed_ns").getAsLong() == 1001_000_000_000L));
        assertTrue(evidence.getAsJsonArray("observed_facts").asList().stream().anyMatch(e -> e.getAsJsonObject().get("elapsed_ns").getAsLong() < 100_000_000_000L));
        assertFalse(Files.readString(result.evidenceFile).contains("KEEP_LOCAL"));
        JsonObject report = JsonParser.parseString(Files.readString(result.reportFile)).getAsJsonObject();
        assertEquals(103, report.getAsJsonObject("overview").get("valid_json_records").getAsInt());
        assertEquals(4, report.getAsJsonArray("ablations").size());
    }

    @Test void syntheticMenuFlowsPreservePacketSequenceButNeverExportRawNbtEvenWithTextConsent() throws Exception {
        String session = "private-raw-menu-session";
        Map<String, Object> menuItem = new LinkedHashMap<>();
        menuItem.put("item", "minecraft:diamond"); menuItem.put("count", 1);
        menuItem.put("display_name", "§b兑换按钮");
        menuItem.put("lore", List.of("点击兑换", "联系 private@example.test https://private.example.test sk-private123456"));
        menuItem.put("item_nbt_snbt", "{id:\"minecraft:diamond\",components:{secret:\"RAW_NBT_SENTINEL\"}}");
        menuItem.put("components_nbt_snbt", "{secret:\"RAW_COMPONENTS_SENTINEL\"}");
        menuItem.put("custom_data_snbt", "{secret:\"RAW_CUSTOM_DATA_SENTINEL\"}");
        menuItem.put("component_ids", List.of("RAW_COMPONENT_IDS_SENTINEL"));
        menuItem.put("nbt", Map.of("secret", "RAW_LEGACY_NBT_SENTINEL"));
        menuItem.put("components", Map.of("secret", "RAW_COMPONENT_OBJECT_SENTINEL"));
        List<Map<String, ?>> stacks = new ArrayList<>();
        for (int i = 0; i < 63; i++) stacks.add(Map.of("item", "minecraft:air", "count", 0));
        stacks.set(0, menuItem);
        stacks.set(27, Map.of("item", "minecraft:stone", "count", 64, "display_name", "PLAYER_INVENTORY_SENTINEL"));
        List<String> rows = List.of(
                row(session, 1, 0, "session_start", Map.of()),
                row(session, 2, 1_000_000_000L, "semantic_action", Map.of("action", "use_item", "context", Map.of("hand", "MAIN_HAND", "main_hand", menuItem, "chat", "RAW_CHAT_SENTINEL"))),
                row(session, 3, 1_010_000_000L, "packet", Map.of("direction", "C2S", "packet_id", "minecraft:use_item", "hand", "MAIN_HAND")),
                row(session, 4, 1_020_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:open_screen", "sync_id", 7, "screen_type", "minecraft:generic_9x3", "title", "§a兑换菜单")),
                row(session, 5, 1_030_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:container_set_content", "sync_id", 7, "slot_count", 63, "revision", 1, "stacks", stacks, "cursor", menuItem)),
                row(session, 6, 3_000_000_000L, "semantic_action", Map.of("action", "click_slot", "context", Map.of("sync_id", 7, "slot", 0, "button", 0, "click_type", "PICKUP", "clicked_stack", menuItem))),
                // A cross-thread time regression must not be sorted or rewritten into a invented delay.
                row(session, 7, 2_990_000_000L, "packet", Map.of("direction", "C2S", "packet_id", "minecraft:container_click", "sync_id", 7, "slot", 0, "button", 0, "click_type", "PICKUP")),
                row(session, 8, 3_010_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:container_set_slot", "sync_id", 7, "slot", 0, "stack", Map.of("item", "minecraft:air", "count", 0))),
                row(session, 9, 3_020_000_000L, "packet", Map.of("direction", "C2S", "packet_id", "minecraft:container_close", "sync_id", 7)),
                row(session, 10, 3_030_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:container_close", "sync_id", 7)),
                end(session, 5_000_000_000L));
        Path trace = write("synthetic-menu-nbt-privacy.jsonl", rows);
        String rawHash = TraceParser.sha256(trace);
        for (boolean includeText : List.of(false, true)) {
            var result = AnalysisPipeline.analyze(trace, directory.resolve("menu-nbt-" + includeText), includeText);
            assertEquals(rawHash, TraceParser.sha256(trace));
            assertTrue(Files.readString(trace).contains("RAW_NBT_SENTINEL"));
            assertTrue(result.evidenceForAi.getBytes(StandardCharsets.UTF_8).length <= AnalysisPipeline.AI_MAX_BYTES);
            assertEquals(result.evidenceForAi, Files.readString(result.reportFile.getParent().resolve("ai-summary.json")));
            assertFalse(result.evidenceForAi.contains("RAW_"));
            assertFalse(result.evidenceForAi.contains(session));
            assertFalse(result.evidenceForAi.contains("PLAYER_INVENTORY_SENTINEL"));
            assertFalse(result.evidenceForAi.contains("private@example.test"));
            assertFalse(result.evidenceForAi.contains("https://private.example.test"));
            assertFalse(result.evidenceForAi.contains("sk-private123456"));
            JsonObject ai = JsonParser.parseString(result.evidenceForAi).getAsJsonObject();
            assertEquals("menu-interaction-evidence-v1", ai.get("schema").getAsString());
            assertEquals(includeText, ai.get("menu_text_authorized").getAsBoolean());
            assertEquals(1, ai.getAsJsonArray("flows").size());
            JsonObject flow = ai.getAsJsonArray("flows").get(0).getAsJsonObject();
            assertEquals(7, flow.get("sync_id").getAsInt());
            assertTrue(flow.get("contents_packet_seen").getAsBoolean());
            assertTrue(flow.get("session_complete").getAsBoolean());
            assertEquals(includeText, flow.has("title"));
            if (includeText) {
                assertEquals("兑换菜单", flow.get("title").getAsString());
                assertTrue(result.evidenceForAi.contains("兑换按钮"));
                assertTrue(result.evidenceForAi.contains("点击兑换"));
                assertTrue(result.evidenceForAi.contains("[redacted_email]"));
                assertTrue(result.evidenceForAi.contains("[redacted_url]"));
                assertTrue(result.evidenceForAi.contains("[redacted_token]"));
            } else {
                assertFalse(result.evidenceForAi.contains("兑换"));
                assertNoJsonKeys(ai, Set.of("title", "display_name", "lore"));
            }
            assertNoJsonKeys(ai, Set.of("item_nbt_snbt", "components_nbt_snbt", "custom_data_snbt", "component_ids", "nbt", "components", "chat"));
            JsonArray steps = flow.getAsJsonArray("steps");
            List<String> expected = List.of("player_intent", "outbound_attempt", "menu_open", "menu_contents", "player_intent", "outbound_click", "slot_update", "close_request", "server_close");
            long[] times = {1_000_000_000L, 1_010_000_000L, 1_020_000_000L, 1_030_000_000L, 3_000_000_000L, 2_990_000_000L, 3_010_000_000L, 3_020_000_000L, 3_030_000_000L};
            assertEquals(expected.size(), steps.size());
            assertEquals(expected.size(), ai.get("retained_steps").getAsInt());
            assertEquals(0, ai.get("budget_omitted_steps").getAsInt());
            for (int i = 0; i < steps.size(); i++) {
                JsonObject step = steps.get(i).getAsJsonObject();
                assertEquals(expected.get(i), step.get("step").getAsString());
                assertStepIdentity(step, i + 2, times[i], i + 2, i + 1);
            }
            JsonObject contents = steps.get(3).getAsJsonObject().getAsJsonObject("fields");
            assertEquals(63, contents.get("recorded_total_slots").getAsInt());
            assertEquals(27, contents.get("container_slot_count").getAsInt());
            assertEquals(36, contents.get("player_inventory_slots_excluded").getAsInt());
            assertFalse(contents.get("contents_missing_or_truncated").getAsBoolean());
            assertEquals(26, contents.getAsJsonArray("empty_slots").size());
            assertEquals(1, contents.getAsJsonArray("nonempty_slots").size());
            assertEquals("minecraft:diamond", contents.getAsJsonArray("nonempty_slots").get(0).getAsJsonObject().getAsJsonObject("stack").get("item").getAsString());
            assertEquals("minecraft:diamond", steps.get(5).getAsJsonObject().getAsJsonObject("fields").getAsJsonObject("clicked_stack").get("item").getAsString());
            JsonObject update = steps.get(6).getAsJsonObject().getAsJsonObject("fields");
            assertEquals("minecraft:diamond", update.getAsJsonObject("before").get("item").getAsString());
            assertEquals("minecraft:air", update.getAsJsonObject("after").get("item").getAsString());
            assertEquals("client_write_attempt_not_confirmation", steps.get(7).getAsJsonObject().get("source").getAsString());
            assertEquals("decoded_S2C", steps.get(8).getAsJsonObject().get("source").getAsString());
            assertFalse(Files.readString(result.evidenceFile).contains("RAW_"));
            assertFalse(Files.readString(result.modelFile).contains("RAW_"));
            String localTimeline = Files.readString(result.reportFile.getParent().resolve("menu-interaction-timeline.json"));
            assertFalse(localTimeline.contains("RAW_"));
        }
    }

    @Test void syntheticAiFlowBudgetKeepsRecentMenusWithoutRenumberingEvidence() throws Exception {
        List<String> rows = new ArrayList<>();
        String session = "many-menus"; int seq = 1;
        rows.add(row(session, seq, 0, "session_start", Map.of()));
        for (int i = 1; i <= 12; i++) {
            long time = i * 10_000_000_000L;
            rows.add(row(session, ++seq, time, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:open_screen", "sync_id", i, "screen_type", "minecraft:generic_9x3", "title", "PRIVATE_MENU_TITLE_" + i)));
            rows.add(row(session, ++seq, time + 1_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:container_close", "sync_id", i)));
        }
        rows.add(end(session, 130_000_000_000L));
        var result = AnalysisPipeline.analyze(write("synthetic-ai-flow-budget.jsonl", rows), directory.resolve("ai-flow-budget"));
        assertTrue(result.evidenceForAi.getBytes(StandardCharsets.UTF_8).length <= AnalysisPipeline.AI_MAX_BYTES);
        assertFalse(result.evidenceForAi.contains("PRIVATE_MENU_TITLE_"));
        JsonObject ai = JsonParser.parseString(result.evidenceForAi).getAsJsonObject();
        assertEquals(12, ai.get("menu_open_count").getAsInt());
        assertEquals(8, ai.get("retained_flows").getAsInt());
        assertEquals(4, ai.get("omitted_local_flows").getAsInt());
        assertEquals(0, ai.get("omitted_menu_flows").getAsInt());
        assertEquals(16, ai.get("retained_steps").getAsInt());
        JsonArray flows = ai.getAsJsonArray("flows");
        assertEquals(8, flows.size());
        for (int i = 0; i < flows.size(); i++) {
            int menu = i + 5;
            JsonObject flow = flows.get(i).getAsJsonObject();
            assertEquals("menu-" + menu, flow.get("flow_id").getAsString());
            assertEquals(menu, flow.get("sync_id").getAsInt());
            assertEquals(0, flow.get("omitted_steps").getAsInt());
            assertEquals(2, flow.get("ai_retained_steps").getAsInt());
            assertEquals(0, flow.get("ai_omitted_steps").getAsInt());
            JsonArray steps = flow.getAsJsonArray("steps");
            assertEquals(2, steps.size());
            assertEquals("menu_open", steps.get(0).getAsJsonObject().get("step").getAsString());
            assertStepIdentity(steps.get(0).getAsJsonObject(), menu * 2, menu * 10_000_000_000L, menu * 2, 1);
            assertEquals("server_close", steps.get(1).getAsJsonObject().get("step").getAsString());
            assertStepIdentity(steps.get(1).getAsJsonObject(), menu * 2 + 1, menu * 10_000_000_000L + 1_000_000L, menu * 2 + 1, 2);
        }
        JsonObject timeline = JsonParser.parseString(Files.readString(result.reportFile.getParent().resolve("menu-interaction-timeline.json"))).getAsJsonObject();
        assertEquals(12, timeline.getAsJsonArray("flows").size()); // AI pruning does not shrink the local timeline.
    }

    private static void assertStepIdentity(JsonObject step, long seq, long time, int line, int index) {
        assertEquals(seq, step.get("sequence").getAsLong());
        assertEquals(time, step.get("elapsed_ns").getAsLong());
        assertEquals(time / 1_000_000L, step.get("t_ms").getAsLong());
        assertTrue(step.get("evidence_id").getAsString().endsWith(":e" + line));
        assertEquals(index, step.get("flow_step_index").getAsInt());
    }
    private static void assertNoJsonKeys(JsonElement value, Set<String> forbidden) {
        if (value.isJsonObject()) {
            for (var entry : value.getAsJsonObject().entrySet()) {
                assertFalse(forbidden.contains(entry.getKey()), "Forbidden export key: " + entry.getKey());
                assertNoJsonKeys(entry.getValue(), forbidden);
            }
        } else if (value.isJsonArray()) for (JsonElement child : value.getAsJsonArray()) assertNoJsonKeys(child, forbidden);
    }

    private Path synthetic(String id, int sync, long wait, boolean repetition, String reward) throws Exception {
        List<String> rows = new ArrayList<>(); int seq = 0;
        rows.add(row(id, ++seq, 0, "session_start", Map.of("scope", "client_visible", "fixture", "SYNTHETIC")));
        rows.add(row(id, ++seq, 1_000_000_000L, "semantic_action", Map.of("id", id + "action", "action", "use_item", "client_tick", 20, "context", Map.of("hand", "MAIN_HAND", "role", "allowed", "sync_id", 0, "screen_open", false, "wait_ms", 0, "main_hand", Map.of("item", "minecraft:compass", "count", 1)))));
        rows.add(row(id, ++seq, 1_010_000_000L, "packet", Map.of("direction", "C2S", "packet_id", "minecraft:use_item", "action", "use_item", "hand", "MAIN_HAND")));
        rows.add(row(id, ++seq, 1_020_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:open_screen", "sync_id", sync, "screen_type", "minecraft:generic_9x3")));
        rows.add(row(id, ++seq, 1_030_000_000L, "server_projection_diff", Map.of("changes", Map.of("menu_sync", pair(null, sync), "menu_type", pair(null, "minecraft:generic_9x3"), "menu_open", pair(null, true)))));
        rows.add(row(id, ++seq, 3_000_000_000L, "semantic_action", Map.of("action", "click_slot", "context", Map.of("sync_id", sync, "slot", 13, "button", 0, "click_type", "PICKUP", "role", "allowed", "screen_open", true, "wait_ms", wait))));
        rows.add(row(id, ++seq, 3_010_000_000L, "packet", Map.of("direction", "C2S", "packet_id", "minecraft:container_click", "action", "click_slot", "sync_id", sync, "slot", 13, "button", 0, "click_type", "PICKUP")));
        rows.add(row(id, ++seq, 3_020_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:container_set_slot", "sync_id", 0, "slot", 5, "stack", Map.of("item", "minecraft:" + reward, "count", 1))));
        if (repetition) {
            rows.add(row(id, ++seq, 5_000_000_000L, "semantic_action", Map.of("action", "click_slot", "context", Map.of("sync_id", sync, "slot", 13, "button", 0, "click_type", "PICKUP", "role", "allowed", "screen_open", true, "wait_ms", 6000))));
            rows.add(row(id, ++seq, 5_010_000_000L, "packet", Map.of("direction", "C2S", "packet_id", "minecraft:container_click", "action", "click_slot", "sync_id", sync, "slot", 13, "button", 0, "click_type", "PICKUP")));
            rows.add(row(id, ++seq, 5_020_000_000L, "packet", Map.of("direction", "S2C", "packet_id", "minecraft:container_set_slot", "sync_id", 0, "slot", 5, "stack", Map.of("item", "minecraft:diamond", "count", 2))));
        }
        rows.add(end(id, repetition ? 7_000_000_000L : 5_000_000_000L));
        return write("synthetic-" + id + ".jsonl", rows);
    }
    private Session parse(Path trace) throws Exception { return new TraceParser().parse(trace).sessions().getFirst(); }
    private Path write(String name, List<String> rows) throws Exception { Path path = directory.resolve(name); Files.write(path, rows, StandardCharsets.UTF_8); return path; }
    private static String row(String session, long seq, long elapsed, String kind, Map<String, ?> fields) { return GSON.toJson(Map.of("session", session, "seq", seq, "elapsed_ns", elapsed, "kind", kind, "fields", fields)); }
    private static String end(String session, long elapsed) { return GSON.toJson(Map.of("session", session, "elapsed_ns", elapsed, "kind", "session_end", "dropped", 0)); }
    private static Map<String, Object> pair(Object before, Object after) { Map<String, Object> pair = new LinkedHashMap<>(); pair.put("before", before); pair.put("after", after); return pair; }
}
