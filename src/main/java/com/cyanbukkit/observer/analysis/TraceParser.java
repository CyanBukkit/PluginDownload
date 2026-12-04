package com.cyanbukkit.observer.analysis;

import com.google.gson.*;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import static com.cyanbukkit.observer.analysis.TraceData.*;

/** Hostile JSON is re-projected onto a bounded whitelist; raw input is never exported. */
public final class TraceParser {
    public static final long MAX_BYTES = 32L * 1024 * 1024;
    private static final Set<String> REGISTRY_IDS = Set.of(("air stone granite diorite andesite deepslate dirt grass_block sand gravel cobblestone bedrock water lava oak_log oak_planks spruce_log spruce_planks birch_log birch_planks chest trapped_chest barrel furnace blast_furnace smoker crafting_table anvil hopper beacon brewing_stand enchanting_table dispenser dropper diamond diamond_block diamond_ore emerald emerald_block emerald_ore coal coal_block iron_ingot iron_block iron_ore gold_ingot gold_block gold_ore netherite_ingot netherite_block redstone lapis_lazuli copper_ingot copper_block quartz stick torch compass recovery_compass clock paper book written_book writable_book map filled_map apple golden_apple enchanted_golden_apple bread cooked_beef cooked_porkchop cooked_chicken carrot potato baked_potato potion splash_potion lingering_potion honey_bottle glass_bottle bucket water_bucket lava_bucket milk_bucket snowball egg ender_pearl experience_bottle bow crossbow arrow spectral_arrow trident shield diamond_sword iron_sword netherite_sword wooden_sword stone_sword diamond_pickaxe iron_pickaxe netherite_pickaxe wooden_pickaxe stone_pickaxe diamond_axe iron_axe netherite_axe fishing_rod shears flint_and_steel fire_charge diamond_helmet diamond_chestplate diamond_leggings diamond_boots iron_helmet iron_chestplate iron_leggings iron_boots leather_helmet leather_chestplate leather_leggings leather_boots elytra nether_star barrier light white_wool red_wool blue_wool white_stained_glass red_stained_glass black_stained_glass gray_stained_glass_pane lime_stained_glass_pane red_stained_glass_pane spawn_egg zombie_spawn_egg skeleton_spawn_egg villager_spawn_egg player item experience_orb zombie skeleton creeper spider enderman pig cow sheep chicken villager armor_stand minecart boat oak_boat chest_minecart tnt firework_rocket item_frame glow_item_frame display item_display block_display text_display fishing_bobber").split(" "));
    private static final Set<String> ACTIONS = Set.of("use_item", "use_block", "swing", "click_slot", "attack_entity", "interact_entity", "break_block", "drop_item", "swap_hands", "move", "jump", "sneak", "sprint", "close_screen", "select_slot", "wait", "close_menu", "reconnect", "reset", "probe", "use_entity", "attack_block", "unknown");
    private static final Set<String> NUMBERS = Set.of("sync_id", "revision", "sequence", "slot", "button", "health", "food", "saturation", "count", "client_tick", "selected_slot", "extraction_errors", "item_nbt_errors", "dropped", "wait_ms", "entity_id", "score_value", "cooldown_ticks", "menu_sync", "x", "y", "z", "player_count", "experience_level", "experience_progress", "experience_total", "equipment_count");
    private static final Set<String> STATES = Set.of("sync_id", "screen_open", "slots", "cursor", "main_hand", "off_hand", "health", "food", "saturation", "selected_slot", "screen_type", "menu_sync", "menu_type", "menu_open", "score_value", "cooldown_ticks", "entities_visibility_lost", "chunk_visibility_lost", "scoreboard_objective_mode", "scoreboard_score_reset", "experience_level", "experience_progress", "experience_total");
    private static final Set<String> PACKETS = Set.of("player_interact_item", "player_interact_block", "swing", "hand_swing", "click_slot", "open_screen", "screen_handler_slot_update", "inventory", "health_update", "update_health", "player_action", "player_interact_entity", "close_handled_screen", "close_screen", "update_selected_slot", "player_position", "player_position_and_look", "player_look", "player_on_ground", "player_move", "block_update", "chunk_delta_update", "play_sound", "sound", "entity_status", "game_state_change", "cooldown", "set_cursor_item", "set_player_inventory", "screen_handler_property_update", "use_item", "use_item_on", "container_click", "container_set_slot", "container_set_content", "set_health", "container_close", "set_cooldown", "add_entity", "remove_entities", "forget_level_chunk", "set_score", "system_chat", "block_changed_ack", "set_objective", "set_display_objective", "reset_score", "set_player_team", "boss_event", "set_action_bar_text", "set_title_text", "set_subtitle_text", "set_titles_animation", "clear_titles", "player_chat", "disguised_chat", "level_particles", "set_experience", "tab_list");
    private static final Set<String> SCREENS = Set.of("generic_9x1", "generic_9x2", "generic_9x3", "generic_9x4", "generic_9x5", "generic_9x6", "generic_3x3", "crafting", "furnace", "blast_furnace", "smoker", "anvil", "hopper", "merchant", "beacon", "brewing_stand", "enchantment", "cartography_table", "stonecutter", "loom", "grindstone", "smithing");
    private static final Set<String> DISPLAY_SLOTS = Set.of("list", "sidebar", "below_name",
            "sidebar.team.black", "sidebar.team.dark_blue", "sidebar.team.dark_green", "sidebar.team.dark_aqua",
            "sidebar.team.dark_red", "sidebar.team.dark_purple", "sidebar.team.gold", "sidebar.team.gray",
            "sidebar.team.dark_gray", "sidebar.team.blue", "sidebar.team.green", "sidebar.team.aqua",
            "sidebar.team.red", "sidebar.team.light_purple", "sidebar.team.yellow", "sidebar.team.white");
    private static final Set<String> TEAM_OPERATIONS = Set.of("add", "remove", "change", "none");
    private static final Set<String> EQUIPMENT_SLOTS = Set.of("mainhand", "offhand", "feet", "legs", "chest", "head", "body", "saddle");
    private static final Set<String> BOSSBAR_ACTIONS = Set.of("add", "remove", "update_progress", "update_name", "update_style", "update_properties");
    private static final Set<String> BOSSBAR_COLORS = Set.of("pink", "blue", "red", "green", "yellow", "purple", "white");
    private static final Set<String> BOSSBAR_STYLES = Set.of("progress", "notched_6", "notched_10", "notched_12", "notched_20");
    private static final Set<String> PARTICLES = Set.of(("ambient_entity_effect angry_villager ash block block_marker bubble bubble_column_up bubble_pop campfire_cosy_smoke campfire_signal_smoke cherry_leaves cloud composter crimson_spore crit current_down damage_indicator dragon_breath dripping_dripstone_lava dripping_dripstone_water dripping_honey dripping_lava dripping_obsidian_tear dripping_water dust dust_color_transition dust_pillar effect egg_crack elder_guardian electric_spark enchant enchanted_hit end_rod entity_effect explosion explosion_emitter falling_dripstone_lava falling_dripstone_water falling_dust falling_honey falling_lava falling_nectar falling_obsidian_tear falling_spore_blossom falling_water firework fishing flame flash glow glow_squid_ink happy_villager heart instant_effect item item_cobweb item_slime item_snowball large_smoke lava mycelium nautilus note ominous_spawning pale_oak_leaves poof portal rain reverse_portal sculk_charge sculk_soul smoke sneeze snowflake sonic_boom soul soul_fire_flame spore_blossom_air spit splash squid_ink sweep_attack totem_of_undying trial_omen trial_spawner_detection underwater vault_connection vibration warped_spore wax_off wax_on white_ash white_smoke witch").split(" "));

    public static final long MAX_SCAN_BYTES = 1024L * 1024 * 1024;
    public static final int MAX_SCAN_ROWS = 5_000_000, MAX_LINE_CHARS = 2 * 1024 * 1024;
    private static final int RESEARCH_ROWS = 4096, RESEARCH_FIELD_BYTES = 2 * 1024 * 1024, RESEARCH_ACTIONS = 128;
    private static final Set<String> KINDS = Set.of("session_start", "session_end", "environment", "packet", "semantic_action", "visible_state_diff", "server_projection_diff", "manual_marker", "recorder_stats", "menu_snapshot", "menu_update", "client_menu_diff", "client_menu_metadata", "client_inventory_diff");
    // Type labels only, not decoded payload recognition or permission to predict these packets.
    private static final Set<String> TYPE_LABELS = Set.of(("client_tick_end ping pong move_entity_pos move_entity_pos_rot move_entity_rot teleport_entity entity_position_sync set_entity_data set_entity_motion rotate_head animate damage_event update_attributes set_equipment bundle delimiter keep_alive chunk_batch_start chunk_batch_finished chunk_batch_received level_chunk_with_light light_update level_event block_event section_blocks_update ticking_step ticking_state time update_time set_time set_default_spawn_position set_chunk_cache_center set_chunk_cache_radius set_simulation_distance set_border_center set_border_size set_border_lerp_size set_border_warning_delay set_border_warning_distance initialize_border player_info_update player_info_remove delete_chat command_suggestions commands custom_payload resource_pack_push resource_pack_pop update_recipes recipe_book_add recipe_book_remove recipe_book_settings advancements select_advancements update_advancements update_tags login respawn change_difficulty player_abilities player_loaded client_information player_input player_command move_player_pos move_player_pos_rot move_player_rot move_player_status accept_teleportation container_ack container_set_data set_camera set_passengers sound_entity stop_sound hurt_animation explosion pickup_item take_item_entity add_experience_orb disconnect enabled_features server_data store_cookie cookie_request transfer projectile_power debug_sample test_instance_block_status waypoint").split(" "));
    private static final Set<String> NOISE_TYPES = Set.of(("client_tick_end ping pong keep_alive move_entity_pos move_entity_pos_rot move_entity_rot teleport_entity entity_position_sync set_entity_data set_entity_motion rotate_head animate level_particles sound sound_entity play_sound player_position player_position_and_look player_look player_on_ground player_move move_player_pos move_player_pos_rot move_player_rot move_player_status player_input time update_time set_time level_chunk_with_light light_update chunk_batch_start chunk_batch_finished chunk_batch_received").split(" "));

    /** Research parsing is deliberately small; use scan/analyze for arbitrarily long bounded overviews. */
    public Parsed parse(Path path) throws IOException {
        Scan scan = scan(path);
        if (!scan.researchFit()) throw new IOException("Trace exceeds bounded whole-session research capacity (4096 observations / 2 MiB fields / 128 action candidates, additionally bounded action-field complexity); use single-trace analyze for a streaming overview. Raw trace is unchanged.");
        return scan.parsed();
    }
    public record Scan(Parsed parsed, JsonObject overview, JsonArray segments, JsonArray examples, boolean researchFit,
                       JsonObject interactionTimeline) {
        public Scan(Parsed parsed, JsonObject overview, JsonArray segments, JsonArray examples, boolean researchFit) {
            this(parsed, overview, segments, examples, researchFit, new JsonObject());
        }
    }

    /** Full scan, fixed retained budgets. Every valid record is counted, never a head-only truncation. */
    public Scan scan(Path path) throws IOException {
        long size = Files.size(path);
        if (size > MAX_SCAN_BYTES) throw new IOException("Trace exceeds streaming limit of 1 GiB; split at real session boundaries. Raw trace is unchanged.");
        long deadline = System.nanoTime() + 120_000_000_000L, modified = Files.getLastModifiedTime(path).toMillis();
        String hash = sha256(path), prefix = "s-" + hash.substring(0, 12) + "-";
        long[] scannedChars = {0};
        List<Session> sessions = new ArrayList<>(); List<String> warnings = new ArrayList<>();
        JsonArray sessionRows = new JsonArray(); Map<String, Long> kinds = new TreeMap<>(), packets = new TreeMap<>(), directions = new TreeMap<>(), noise = new TreeMap<>();
        List<Segment> segments = new ArrayList<>(); Segment segment = null;
        Builder active = null; int lineNo = 0, ordinal = 0, retained = 0, fieldBytes = 0;
        long valid = 0, rejected = 0, blanks = 0, outside = 0, mismatch = 0, downstream = 0, excluded = 0, emptyDiffs = 0, dropped = 0, semantic = 0, menuSnapshots = 0, menuBoundaries = 0, actionCandidates = 0;
        boolean researchFit = true; long timeWidth = 30_000_000_000L;
        MenuInteractionTimeline interactionTimeline = new MenuInteractionTimeline();
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            BoundedLine line;
            while ((line = readLine(reader, scannedChars, deadline)) != null) {
                if (++lineNo > MAX_SCAN_ROWS) throw new IOException("Trace exceeds streaming limit of 5,000,000 rows; split at real session boundaries. Raw trace is unchanged.");
                if ((lineNo & 1023) == 0 && System.nanoTime() > deadline) throw new IOException("Trace exceeds streaming scan time budget of 120 seconds; use a smaller real-session file. Raw trace is unchanged.");
                if (line.oversized() || !boundedDepth(line.text())) {
                    rejected++; warning(warnings, "Rejected record exceeding 2 MiB characters or depth 24 at line " + lineNo);
                    if (active != null) active.issue("rejected_record"); continue;
                }
                if (line.text().isBlank()) { blanks++; continue; }
                JsonObject row;
                try { row = JsonParser.parseString(line.text()).getAsJsonObject(); }
                catch (RuntimeException e) { rejected++; warning(warnings, "Rejected invalid JSON at line " + lineNo); if (active != null) active.issue("invalid_json"); continue; }
                valid++; String rawKind = string(row, "kind", "unknown"), kind = KINDS.contains(rawKind) ? rawKind : "unknown_kind-" + sha256(rawKind).substring(0, 16);
                increment(kinds, kind);
                JsonObject raw = object(row, "fields"), fields = sanitizeFields(rawKind, raw);
                String packet = "";
                if ("packet".equals(kind)) {
                    String rawPacket = string(raw, "packet_id", "unknown"), base = rawPacket.startsWith("minecraft:") ? rawPacket.substring(10) : rawPacket;
                    packet = rawPacket.startsWith("minecraft:") && (PACKETS.contains(base) || TYPE_LABELS.contains(base)) ? rawPacket : "unknown_type-" + sha256(rawPacket).substring(0, 16);
                    String direction = string(fields, "direction", "UNKNOWN"); increment(directions, direction); increment(packets, direction + ":" + packet);
                    increment(noise, NOISE_TYPES.contains(base) && !packet.startsWith("unknown_type-") ? "known_background_or_motion" : "not_classified_as_background");
                    if ("S2C".equals(direction)) { downstream++; if ("unknown_packet".equals(string(fields, "packet_id", ""))) excluded++; }
                }
                if ("semantic_action".equals(kind)) { semantic++; actionCandidates++; }
                else if ("packet".equals(kind) && "C2S".equals(string(fields, "direction", "")) && fields.has("action")) actionCandidates++;
                if ("menu_snapshot".equals(kind)) menuSnapshots++;
                if (("visible_state_diff".equals(kind) || "server_projection_diff".equals(kind)) && object(fields, "changes").isEmpty()) emptyDiffs++;
                if ("session_start".equals(kind)) {
                    if (++ordinal > 128) throw new IOException("Trace exceeds 128 real sessions per streaming scan; analyze smaller session groups.");
                    if (active != null) { active.issue("missing_session_end"); finish(active, false, sessions, sessionRows); }
                    active = new Builder(prefix + ordinal, string(row, "session", "")); segment = null;
                }
                String sessionId = active == null ? "outside_explicit_session" : active.id;
                long elapsed = integer(row, "elapsed_ns", -1), seq = integer(row, "seq", -1);
                boolean boundary = "minecraft:open_screen".equals(packet) || "minecraft:container_close".equals(packet) || "minecraft:close_screen".equals(packet) || "minecraft:close_handled_screen".equals(packet);
                if (boundary) menuBoundaries++;
                if (segment == null || boundary || elapsed >= 0 && segment.start >= 0 && elapsed - segment.start >= timeWidth) {
                    if (segments.size() >= 128) {
                        List<Segment> merged = new ArrayList<>(); for (int i = 0; i < segments.size(); i += 2) merged.add(Segment.merge(segments.get(i), segments.get(i + 1)));
                        segments = merged; timeWidth = Math.min(Long.MAX_VALUE / 2, timeWidth * 2);
                    }
                    segment = new Segment(sessionId, elapsed, boundary ? "menu_boundary" : "session_or_time_window"); segments.add(segment);
                }
                segment.add(kind, elapsed, boundary);
                if (active == null) { outside++; warning(warnings, "Ignored record outside explicit session at line " + lineNo); continue; }
                if (!active.rawId.equals(string(row, "session", ""))) { mismatch++; active.issue("session_identity_mismatch"); continue; }
                interactionTimeline.accept(active.id, seq, elapsed, lineNo, kind, raw);
                if (elapsed < 0) active.issue("unknown_timing"); else if (elapsed < active.lastTime) active.issue("non_monotonic_time"); else active.lastTime = elapsed;
                if ("session_end".equals(kind)) {
                    long loss = integer(row, "dropped", -1); if (loss < 0) active.issue("unknown_drop_count"); else if (loss > 0) { active.issue("dropped_records"); dropped += loss; }
                    finish(active, true, sessions, sessionRows); active = null; continue;
                }
                if (seq < 0 || seq <= active.lastSeq) active.issue("invalid_sequence"); else { if (active.lastSeq > 0 && seq != active.lastSeq + 1) active.issue("sequence_gap"); active.lastSeq = seq; }
                if ("recorder_stats".equals(kind) && integer(raw, "extraction_errors", 0) > 0) active.issue("extraction_errors");
                if ("recorder_stats".equals(kind) && integer(raw, "item_nbt_errors", 0) > 0) active.issue("item_nbt_capture_errors");
                if (Set.of("menu_snapshot", "menu_update", "client_menu_diff", "client_menu_metadata", "client_inventory_diff").contains(kind)) active.issue("menu_payload_outside_prediction_scope");
                if (KINDS.contains(kind) && !Set.of("environment", "session_end").contains(kind)) {
                    Observation observation = new Observation(active.id + ":e" + lineNo, seq, elapsed, kind, fields);
                    segment.sample(observation, packet);
                    if (researchFit) {
                        fieldBytes += fields.toString().getBytes(StandardCharsets.UTF_8).length;
                        if (++retained > RESEARCH_ROWS || fieldBytes > RESEARCH_FIELD_BYTES || actionCandidates > RESEARCH_ACTIONS
                                || (long)retained * Math.max(1, actionCandidates) > 65_536 || (long)fieldBytes * Math.max(1, actionCandidates) > 8 * 1024 * 1024 || size > MAX_BYTES) {
                            researchFit = false; active.rows.clear();
                            sessions.replaceAll(s -> new Session(s.id(), List.of(), s.complete(), s.qualityIssues(), s.endElapsedNs()));
                        } else active.rows.add(observation);
                    }
                }
            }
        } catch (java.nio.charset.CharacterCodingException invalidEncoding) {
            throw new IOException("Trace is not valid UTF-8 JSONL; no partial results were exported.");
        }
        if (active != null) { active.issue("missing_session_end"); finish(active, false, sessions, sessionRows); }
        if (Files.size(path) != size || Files.getLastModifiedTime(path).toMillis() != modified) throw new IOException("Trace changed during scanning; stop recording and retry. No partial results were exported.");
        JsonObject overview = new JsonObject(); overview.addProperty("raw_sha256", hash); overview.addProperty("raw_bytes", size); overview.addProperty("raw_retained_unchanged", true);
        overview.addProperty("scanned_lines", lineNo); overview.addProperty("valid_json_records", valid); overview.addProperty("rejected_records", rejected); overview.addProperty("blank_lines", blanks);
        overview.addProperty("outside_session_records", outside); overview.addProperty("session_identity_mismatches", mismatch); overview.addProperty("reported_dropped_records", dropped);
        overview.addProperty("semantic_action_records", semantic); overview.addProperty("menu_snapshot_records", menuSnapshots); overview.addProperty("menu_boundary_records", menuBoundaries);
        overview.add("record_kinds", new Gson().toJsonTree(kinds)); overview.add("packet_type_direction_counts", new Gson().toJsonTree(packets)); overview.add("packet_direction_counts", new Gson().toJsonTree(directions)); overview.add("packet_noise_counts", new Gson().toJsonTree(noise));
        overview.addProperty("noise_policy", "Fixed known motion/background packet labels only; not evidence of irrelevance or server causation. Unclassified records remain counted.");
        overview.addProperty("packet_type_policy", "Exact per-label record counts; unknown labels use hash aliases, not recognized payloads. Fixed type-label whitelist does not extend prediction scope.");
        JsonObject coverage = new JsonObject(); coverage.addProperty("total_downstream_packet_records", downstream); coverage.addProperty("recognized_whitelisted_downstream_packets", downstream - excluded); coverage.addProperty("excluded_unknown_downstream_packets", excluded);
        if (downstream == 0) coverage.add("packet_type_coverage", JsonNull.INSTANCE); else coverage.addProperty("packet_type_coverage", (double) (downstream - excluded) / downstream);
        coverage.addProperty("empty_sanitized_projection_records", emptyDiffs); overview.add("observational_scope_coverage", coverage); overview.add("sessions", sessionRows);
        overview.addProperty("complete_session_count", sessions.stream().filter(Session::complete).count()); overview.addProperty("incomplete_session_count", sessions.stream().filter(s -> !s.complete()).count());
        overview.addProperty("segment_policy", "30 second windows and observed open/close menu boundaries; adjacent windows coarsened when 128-budget reached. Never independent training support.");
        JsonArray segmentRows = new JsonArray(), examples = new JsonArray(); for (Segment s : segments) { segmentRows.add(s.json()); for (JsonObject example : s.samples()) examples.add(example); }
        overview.addProperty("segment_count", segmentRows.size()); overview.addProperty("representative_examples_retained", examples.size()); overview.addProperty("records_not_retained_as_examples", Math.max(0, valid - examples.size()));
        overview.addProperty("research_fit", researchFit); overview.add("parser_warnings", new Gson().toJsonTree(warnings));
        return new Scan(new Parsed(sessions, warnings), overview, segmentRows, examples, researchFit,
                interactionTimeline.snapshot());
    }
    private static void finish(Builder active, boolean complete, List<Session> sessions, JsonArray rows) {
        Session session = active.finish(complete); sessions.add(session); JsonObject row = new JsonObject(); row.addProperty("session_id", session.id()); row.addProperty("complete", complete); row.addProperty("end_elapsed_ns", active.lastTime); row.add("quality_issues", new Gson().toJsonTree(session.qualityIssues())); rows.add(row);
    }
    private static void increment(Map<String, Long> map, String key) throws IOException {
        if (!map.containsKey(key) && map.size() >= 256) throw new IOException("Trace exceeds streaming limit of 256 distinct labels; no partial results were exported.");
        map.merge(key, 1L, Long::sum);
    }
    private record BoundedLine(String text, boolean oversized) {}
    // BufferedReader.readLine itself is not bounded: discard an oversized line without allocating it.
    private static BoundedLine readLine(Reader reader, long[] scanned, long deadline) throws IOException {
        StringBuilder line = new StringBuilder(512); boolean oversized = false; int c;
        while ((c = reader.read()) != -1 && c != '\n') {
            if (++scanned[0] > MAX_SCAN_BYTES) throw new IOException("Trace exceeds streaming scan character budget of 1 GiB; no partial results were exported.");
            if ((scanned[0] & 65535) == 0 && System.nanoTime() > deadline) throw new IOException("Trace exceeds streaming scan time budget of 120 seconds; no partial results were exported.");
            if (line.length() < MAX_LINE_CHARS) line.append((char)c); else oversized = true;
        }
        if (c == -1 && line.isEmpty() && !oversized) return null;
        return new BoundedLine(line.toString(), oversized);
    }
    private static final class Segment {
        final String session, reason; final long start; long end, records, boundaries, mergedWindows = 1;
        final Map<String, Long> kinds = new TreeMap<>(); JsonObject first, last, menu, action;
        Segment(String session, long start, String reason) { this.session = session; this.start = start; this.end = start; this.reason = reason; }
        void add(String kind, long elapsed, boolean boundary) { records++; end = elapsed; kinds.merge(kind, 1L, Long::sum); if (boundary) boundaries++; }
        void sample(Observation observation, String packet) {
            JsonObject row = new JsonObject(); row.addProperty("evidence_id", observation.evidenceId()); row.addProperty("session_id", session); row.addProperty("sequence", observation.sequence()); row.addProperty("elapsed_ns", observation.elapsedNs()); row.addProperty("kind", observation.kind());
            JsonObject fields = observation.fields();
            if (fields.toString().getBytes(StandardCharsets.UTF_8).length > 1536) {
                if ("menu_snapshot".equals(observation.kind())) { fields.remove("slots"); fields.addProperty("slots_omitted_due_to_example_budget", true); }
                else { fields = new JsonObject(); fields.addProperty("fields_omitted_due_to_example_budget", true); }
            }
            row.add("observed_fields", fields); row.addProperty("epistemic_status", "SANITIZED_CLIENT_RECORD_NOT_CAUSAL_PROOF");
            if (!packet.isEmpty()) row.addProperty("counted_packet_type", packet);
            if (first == null) first = row; last = row;
            if ("menu_snapshot".equals(observation.kind()) || "minecraft:open_screen".equals(packet)) menu = row;
            if ("semantic_action".equals(observation.kind())) action = row;
        }
        List<JsonObject> samples() { Map<String, JsonObject> unique = new LinkedHashMap<>(); for (JsonObject row : Arrays.asList(first, last, menu, action)) if (row != null) unique.put(row.get("evidence_id").getAsString(), row); return List.copyOf(unique.values()); }
        JsonObject json() { JsonObject row = new JsonObject(); row.addProperty("session_id", session); row.addProperty("start_elapsed_ns", start); row.addProperty("end_elapsed_ns", end); row.addProperty("boundary", reason); row.addProperty("records", records); row.addProperty("menu_boundaries", boundaries); row.addProperty("merged_windows", mergedWindows); row.add("record_kinds", new Gson().toJsonTree(kinds)); return row; }
        static Segment merge(Segment a, Segment b) { Segment result = new Segment(a.session.equals(b.session) ? a.session : "multiple_real_sessions", a.start, "coarsened_adjacent_windows"); result.end = b.end; result.records = a.records + b.records; result.boundaries = a.boundaries + b.boundaries; result.mergedWindows = a.mergedWindows + b.mergedWindows; result.kinds.putAll(a.kinds); b.kinds.forEach((k,v) -> result.kinds.merge(k,v,Long::sum)); result.first = a.first != null ? a.first : b.first; result.last = b.last != null ? b.last : a.last; result.menu = b.menu != null ? b.menu : a.menu; result.action = b.action != null ? b.action : a.action; return result; }
    }

    public static JsonObject sanitizeFields(String kind, JsonObject raw) {
        JsonObject out = new JsonObject();
        if ("packet".equals(kind)) {
            String direction = string(raw, "direction", "UNKNOWN");
            out.addProperty("direction", Set.of("C2S", "S2C").contains(direction) ? direction : "UNKNOWN");
            String packet = string(raw, "packet_id", "unknown").replace("minecraft:", "");
            out.addProperty("packet_id", PACKETS.contains(packet) ? "minecraft:" + packet : "unknown_packet");
            copyContext(raw, out);
            if (raw.has("action")) out.addProperty("action", safeAction(string(raw, "action", "unknown")));
            copyStack(raw, out, "stack"); copyStack(raw, out, "cursor"); copyStacks(raw, out, "stacks");
            for (String key : List.of("message_received", "text_omitted", "identity_omitted")) if (isBoolean(raw.get(key))) out.add(key, raw.get(key));
            for (String key : List.of("has_display_override", "has_number_format", "score_reset", "objective_cleared")) if (isBoolean(raw.get(key))) out.add(key, raw.get(key));
            for (String key : List.of("overlay", "actionbar_received", "title_received", "subtitle_received", "title_cleared",
                    "reset_times", "chat_received", "profileless", "has_unsigned_content", "has_signature",
                    "particle_received", "force_spawn", "important", "darken_sky", "dragon_music", "thicken_fog", "tab_list_received")) if (isBoolean(raw.get(key))) out.add(key, raw.get(key));
            if (raw.has("equipment_slots")) {
                JsonArray slots = new JsonArray();
                JsonElement list = raw.get("equipment_slots");
                if (list.isJsonArray()) for (JsonElement entry : list.getAsJsonArray()) {
                    if (entry.isJsonPrimitive() && EQUIPMENT_SLOTS.contains(entry.getAsString())) slots.add(entry.getAsString());
                }
                out.add("equipment_slots", slots);
            }
            copyNumber(raw, out, "player_count");
            for (String key : List.of("progress", "fade_in", "stay", "fade_out", "particle_speed", "particle_count")) copyNumber(raw, out, key);
            String bossbarAction = string(raw, "bossbar_action", "");
            if (BOSSBAR_ACTIONS.contains(bossbarAction)) out.addProperty("bossbar_action", bossbarAction);
            String bossbarColor = string(raw, "color", "");
            if (BOSSBAR_COLORS.contains(bossbarColor)) out.addProperty("color", bossbarColor);
            String bossbarStyle = string(raw, "style", "");
            if (BOSSBAR_STYLES.contains(bossbarStyle)) out.addProperty("style", bossbarStyle);
            String particle = string(raw, "particle_type", "").replace("minecraft:", "");
            if (PARTICLES.contains(particle)) out.addProperty("particle_type", "minecraft:" + particle);
            for (String key : List.of("particle_pos", "particle_offset")) if (raw.has(key)) out.add(key, safePosition(raw.get(key)));
            String objectiveMode = string(raw, "objective_mode", "");
            if (Set.of("create", "remove", "update", "unknown").contains(objectiveMode)) out.addProperty("objective_mode", objectiveMode);
            String displaySlot = string(raw, "display_slot", "");
            if (DISPLAY_SLOTS.contains(displaySlot)) out.addProperty("display_slot", displaySlot);
            String renderType = string(raw, "render_type", "");
            if (Set.of("integer", "hearts").contains(renderType)) out.addProperty("render_type", renderType);
            String teamOp = string(raw, "team_operation", ""), playerOp = string(raw, "player_list_operation", "");
            if (TEAM_OPERATIONS.contains(teamOp)) out.addProperty("team_operation", teamOp);
            if (TEAM_OPERATIONS.contains(playerOp)) out.addProperty("player_list_operation", playerOp);
            for (String key : List.of("block", "entity_type", "cooldown_group")) if (raw.has(key)) out.add(key, safeRegistry(raw.get(key)));
            for (String key : List.of("block_pos", "chunk_unloaded")) if (raw.has(key)) out.add(key, safePosition(raw.get(key)));
            if (raw.has("removed_from_client_view")) out.add("removed_from_client_view", safeIds(raw.get("removed_from_client_view")));
        } else if ("semantic_action".equals(kind)) {
            out.addProperty("action", safeAction(string(raw, "action", "unknown")));
            copyNumber(raw, out, "client_tick");
            JsonObject context = new JsonObject(); copyContext(object(raw, "context"), context);
            out.add("context", context); // raw id deliberately excluded; evidence-local alias replaces it
        } else if ("visible_state_diff".equals(kind) || "server_projection_diff".equals(kind)) {
            copyNumber(raw, out, "client_tick");
            out.addProperty("source", "server_projection_diff".equals(kind) ? "decoded_server_projection_not_server_truth" : "client_snapshot_may_include_prediction");
            JsonObject changes = new JsonObject();
            for (var entry : object(raw, "changes").entrySet()) {
                if (!stateKey(entry.getKey()) || !entry.getValue().isJsonObject()) continue;
                JsonObject pair = entry.getValue().getAsJsonObject(), sanitized = new JsonObject();
                for (String side : List.of("before", "after")) sanitized.add(side, safeState(entry.getKey(), pair.get(side)));
                changes.add(entry.getKey(), sanitized);
            }
            out.add("changes", changes);
        } else if (Set.of("menu_snapshot", "menu_update", "client_menu_diff", "client_menu_metadata", "client_inventory_diff").contains(kind)) {
            // Never export local-only title/name/lore/components/registry text, even when newly recorded.
            copyContext(raw, out);
            for (String key : List.of("slot_count", "occupied_slots", "empty_slots", "container_slots", "changed_slots", "total_slots", "snapshot_index", "generation", "items_truncated")) copyNumber(raw, out, key);
            for (String key : List.of("open", "cursor_known", "contents_complete", "item_data_complete", "truncated", "items_truncated", "properties_truncated", "redacted", "binary_payload_complete")) if (isBoolean(raw.get(key))) out.add(key, raw.get(key));
            String status = string(raw, "status", "unknown"); out.addProperty("status", Set.of("opening/awaiting_contents", "awaiting_contents", "unknown", "complete", "partial", "truncated", "closed").contains(status) ? status : "unknown");
            if ("client_menu_diff".equals(kind)) out.addProperty("source", "client_prediction_not_server_truth");
            if ("menu_snapshot".equals(kind)) {
                JsonArray slots = new JsonArray(); JsonElement rawSlots = raw.get("slots");
                if (rawSlots != null && rawSlots.isJsonArray()) { int count = 0; for (JsonElement entry : rawSlots.getAsJsonArray()) {
                    if (++count > 256) break; if (!entry.isJsonObject()) continue; JsonObject slot = new JsonObject(), source = entry.getAsJsonObject(); copyNumber(source, slot, "slot");
                    if (isBoolean(source.get("known"))) slot.add("known", source.get("known")); if (source.has("stack")) slot.add("stack", safeStack(source.get("stack"))); slots.add(slot);
                } }
                out.add("slots", slots); copyStack(raw, out, "cursor");
            }
            out.addProperty("text_and_components_omitted", true);
        } else if ("manual_marker".equals(kind)) copyNumber(raw, out, "client_tick");
        else if ("recorder_stats".equals(kind)) {
            copyNumber(raw, out, "extraction_errors"); copyNumber(raw, out, "item_nbt_errors");
        }
        else if ("session_start".equals(kind)) out.addProperty("scope", "client_visible_only");
        return out;
    }
    public static JsonObject sanitizeContext(JsonObject raw) { JsonObject result = new JsonObject(); copyContext(raw, result); return result; }
    private static void copyContext(JsonObject raw, JsonObject out) {
        for (String key : NUMBERS) copyNumber(raw, out, key);
        String role = string(raw, "role", "");
        if (Set.of("allowed", "denied", "unknown").contains(role)) out.addProperty("role", role);
        String menu = string(raw, "menu", "");
        if (Set.of("open", "closed", "reward", "rewards", "inventory", "unknown").contains(menu)) out.addProperty("menu", menu);
        if (raw.has("screen_open") && isBoolean(raw.get("screen_open"))) out.add("screen_open", raw.get("screen_open"));
        String hand = string(raw, "hand", "");
        if (Set.of("MAIN_HAND", "OFF_HAND").contains(hand)) out.addProperty("hand", hand);
        String click = string(raw, "click_type", "");
        if (Set.of("PICKUP", "QUICK_MOVE", "SWAP", "CLONE", "THROW", "QUICK_CRAFT", "PICKUP_ALL").contains(click)) out.addProperty("click_type", click);
        String screen = string(raw, "screen_type", "").replace("minecraft:", "");
        if (SCREENS.contains(screen)) out.addProperty("screen_type", "minecraft:" + screen);
        for (String key : List.of("main_hand", "off_hand", "cursor")) copyStack(raw, out, key);
    }
    private static JsonElement safeState(String key, JsonElement value) {
        if (value == null || value.isJsonNull()) return JsonNull.INSTANCE;
        if (NUMBERS.contains(key)) return safeNumber(value);
        if ("screen_open".equals(key) || "menu_open".equals(key)) return isBoolean(value) ? value : JsonNull.INSTANCE;
        if ("slots".equals(key) || key.startsWith("inventory:")) return safeStacks(value);
        if (key.startsWith("slot:")) return safeStack(value);
        if (key.startsWith("block:") || key.startsWith("visible_entity:")) return safeRegistry(value);
        if ("entities_visibility_lost".equals(key)) return safeIds(value);
        if ("chunk_visibility_lost".equals(key)) return safePosition(value);
        if (Set.of("main_hand", "off_hand", "cursor").contains(key)) return safeStack(value);
        if (("screen_type".equals(key) || "menu_type".equals(key)) && value.isJsonPrimitive()) {
            String screen = value.getAsString().replace("minecraft:", "");
            return SCREENS.contains(screen) ? new JsonPrimitive("minecraft:" + screen) : JsonNull.INSTANCE;
        }
        if (key.startsWith("scoreboard_display:")) {
            String status = value.isJsonPrimitive() ? value.getAsString() : "";
            return Set.of("shown", "cleared").contains(status) ? new JsonPrimitive(status) : JsonNull.INSTANCE;
        }
        if ("scoreboard_objective_mode".equals(key) && value.isJsonPrimitive()) {
            String mode = value.getAsString();
            return Set.of("create", "remove", "update", "unknown").contains(mode) ? new JsonPrimitive(mode) : JsonNull.INSTANCE;
        }
        if ("scoreboard_score_reset".equals(key)) return isBoolean(value) ? value : JsonNull.INSTANCE;
        if (key.startsWith("entity_equipment:") && value != null && value.isJsonArray()) {
            JsonArray slots = new JsonArray();
            for (JsonElement entry : value.getAsJsonArray())
                if (entry.isJsonPrimitive() && EQUIPMENT_SLOTS.contains(entry.getAsString())) slots.add(entry.getAsString());
            return slots;
        }
        return JsonNull.INSTANCE;
    }
    private static boolean stateKey(String key) {
        return STATES.contains(key) || key.matches("inventory:-?[0-9]{1,6}") || key.matches("slot:-?[0-9]{1,6}:-?[0-9]{1,6}")
                || key.matches("visible_entity:[0-9]{1,10}") || key.matches("entity_equipment:[0-9]{1,10}")
                || key.matches("block:\\{x=-?[0-9]{1,9}, y=-?[0-9]{1,4}, z=-?[0-9]{1,9}\\}")
                || key.matches("scoreboard_display:(list|sidebar|below_name|sidebar\\.team\\.[a-z_]{1,16})");
    }
    private static JsonElement safeRegistry(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return JsonNull.INSTANCE;
        String id = value.getAsString();
        return id.startsWith("minecraft:") && REGISTRY_IDS.contains(id.substring(10)) ? new JsonPrimitive(id) : new JsonPrimitive("unknown_registry_id");
    }
    private static JsonElement safePosition(JsonElement value) {
        JsonObject out = new JsonObject();
        if (value != null && value.isJsonObject()) for (String axis : List.of("x", "y", "z")) copyNumber(value.getAsJsonObject(), out, axis);
        return out;
    }
    private static JsonElement safeIds(JsonElement value) {
        JsonArray out = new JsonArray();
        if (value != null && value.isJsonArray()) { int count = 0; for (JsonElement id : value.getAsJsonArray()) { if (++count > 256) break; JsonElement number = safeNumber(id); if (!number.isJsonNull()) out.add(number); } }
        return out;
    }
    private static void copyNumber(JsonObject raw, JsonObject out, String key) {
        if (raw.has(key)) { JsonElement n = safeNumber(raw.get(key)); if (!n.isJsonNull()) out.add(key, n); }
    }
    private static JsonElement safeNumber(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return JsonNull.INSTANCE;
        try { double n = value.getAsDouble(); return Double.isFinite(n) && Math.abs(n) <= 1_000_000_000_000L ? value.deepCopy() : JsonNull.INSTANCE; }
        catch (RuntimeException e) { return JsonNull.INSTANCE; }
    }
    private static boolean isBoolean(JsonElement value) { return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean(); }
    private static void copyStack(JsonObject raw, JsonObject out, String key) { if (raw.has(key)) out.add(key, safeStack(raw.get(key))); }
    private static void copyStacks(JsonObject raw, JsonObject out, String key) { if (raw.has(key)) out.add(key, safeStacks(raw.get(key))); }
    private static JsonElement safeStack(JsonElement value) {
        if (value == null || !value.isJsonObject()) return JsonNull.INSTANCE;
        JsonObject raw = value.getAsJsonObject(), stack = new JsonObject();
        String item = string(raw, "item", "unknown");
        // Registry identifiers only: no free text, UUID, NBT, auth, custom namespaces or components.
        if (!item.startsWith("minecraft:") || !REGISTRY_IDS.contains(item.substring(10))) item = "unknown_item";
        stack.addProperty("item", item); copyNumber(raw, stack, "count"); return stack;
    }
    private static JsonElement safeStacks(JsonElement value) {
        JsonArray out = new JsonArray();
        if (value != null && value.isJsonArray()) { int n = 0; for (JsonElement entry : value.getAsJsonArray()) { if (++n > 256) break; out.add(safeStack(entry)); } }
        return out;
    }
    public static String safeAction(String action) { return ACTIONS.contains(action) ? action : "unknown"; }
    public static JsonObject object(JsonObject row, String key) { JsonElement value = row.get(key); return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject(); }
    public static String string(JsonObject row, String key, String fallback) { try { JsonElement value = row.get(key); return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : fallback; } catch (RuntimeException e) { return fallback; } }
    public static long integer(JsonObject row, String key, long fallback) { try { JsonElement value = row.get(key); if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return fallback; return value.getAsBigDecimal().longValueExact(); } catch (RuntimeException e) { return fallback; } }
    public static String sha256(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    public static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256"); byte[] buffer = new byte[64 * 1024]; long scanned = 0, deadline = System.nanoTime() + 120_000_000_000L;
            try (InputStream input = Files.newInputStream(path)) { int read; while ((read = input.read(buffer)) != -1) { scanned += read; if (scanned > MAX_SCAN_BYTES) throw new IOException("Trace grew beyond streaming limit of 1 GiB during hashing."); if (System.nanoTime() > deadline) throw new IOException("Trace hashing exceeds 120 second resource limit."); digest.update(buffer, 0, read); } }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static boolean boundedDepth(String text) {
        int depth = 0; boolean quoted = false, escaped = false;
        for (int i = 0; i < text.length(); i++) { char c = text.charAt(i); if (escaped) { escaped = false; continue; } if (quoted && c == '\\') { escaped = true; continue; } if (c == '"') quoted = !quoted; if (!quoted) { if (c == '{' || c == '[') { if (++depth > 24) return false; } else if (c == '}' || c == ']') { if (--depth < 0) return false; } } }
        return depth == 0 && !quoted;
    }
    private static void warning(List<String> warnings, String warning) { if (warnings.size() < 100) warnings.add(warning); }
    private static final class Builder {
        final String id, rawId; final List<Observation> rows = new ArrayList<>(); final Set<String> issues = new LinkedHashSet<>(); long lastTime = -1, lastSeq = 0;
        Builder(String id, String rawId) { this.id = id; this.rawId = rawId; }
        void issue(String issue) { issues.add(issue); }
        Session finish(boolean complete) { return new Session(id, rows, complete, List.copyOf(issues), complete ? lastTime : -1); }
    }
}
