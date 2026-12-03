package com.cyanbukkit.observer.analysis;

import com.google.gson.*;
import java.util.*;
import static com.cyanbukkit.observer.analysis.TraceData.*;

/** Bounded temporal association is evidence of co-observation, never proof of causation. */
public final class EvidenceAnalyzer {
    public enum Mode { DOWNSTREAM_ONLY, BIDIRECTIONAL, WITH_STATE, WITH_EVENT_CONSTRAINTS }
    public record Config(Mode mode, long windowNs, int minimumSessionSupport, int maximumStates, int maximumActions) {
        public Config {
            Objects.requireNonNull(mode);
            if (windowNs < 0 || windowNs > 5_000_000_000L || minimumSessionSupport < 1 || maximumStates < 1 || maximumActions < 1 || maximumActions > 10_000) throw new IllegalArgumentException("Invalid bounded analysis configuration");
        }
        public static Config defaults() { return forMode(Mode.WITH_EVENT_CONSTRAINTS); }
        public static Config forMode(Mode mode) { return new Config(mode, 750_000_000L, 2, 4096, 2048); }
        public boolean upstream() { return mode != Mode.DOWNSTREAM_ONLY; }
        public boolean state() { return mode == Mode.WITH_STATE || mode == Mode.WITH_EVENT_CONSTRAINTS; }
        public boolean eventConstraints() { return mode == Mode.WITH_EVENT_CONSTRAINTS; }
    }
    public record Link(String evidenceId, List<String> actionIds, String status, String role,
                       String signature, List<Long> offsetsNs) {
        public Link { actionIds = List.copyOf(actionIds); offsetsNs = List.copyOf(offsetsNs); }
    }
    public record ActionEvidence(SemanticAction action, JsonObject inputContext, List<String> outputs,
                                 List<String> evidenceRefs, List<String> issues, List<String> eventCandidates) {
        public ActionEvidence { inputContext = inputContext.deepCopy(); outputs = List.copyOf(outputs); evidenceRefs = List.copyOf(evidenceRefs); issues = List.copyOf(issues); eventCandidates = List.copyOf(eventCandidates); }
        @Override public JsonObject inputContext() { return inputContext.deepCopy(); }
        public boolean unambiguous() { return issues.isEmpty() && !"unknown".equals(action.action()); }
    }
    public record Association(String sessionId, List<ActionEvidence> actions, List<Link> links,
                              List<String> issues, Config config) {
        public Association { actions = List.copyOf(actions); links = List.copyOf(links); issues = List.copyOf(issues); }
    }

    public Association associate(Session session, Config config) {
        List<SemanticAction> actions = actions(session, config.maximumActions());
        List<MutableAction> mutable = actions.stream().map(MutableAction::new).toList();
        List<Link> links = new ArrayList<>();
        List<String> globalIssues = new ArrayList<>(session.qualityIssues());
        long actionRecords = session.observations().stream().filter(o -> "semantic_action".equals(o.kind()) || "packet".equals(o.kind()) && "C2S".equals(TraceParser.string(o.fields(), "direction", "")) && o.fields().has("action")).count();
        if (actionRecords > config.maximumActions()) globalIssues.add("action_limit_reached");
        Map<String, JsonElement> visibleState = new TreeMap<>(), serverState = new TreeMap<>();
        int index = 0;
        for (Observation observation : session.observations()) {
            while (index < actions.size() && before(actions.get(index), observation)) {
                MutableAction target = mutable.get(index++);
                if (config.state()) {
                    JsonObject state = new JsonObject(); visibleState.forEach((k, v) -> state.add(k, v.deepCopy()));
                    target.context.add("visible_pre_state", state);
                    JsonObject projected = new JsonObject(); serverState.forEach((k, v) -> projected.add(k, v.deepCopy()));
                    target.context.add("server_pre_state", projected);
                }
            }
            JsonObject fields = observation.fields();
            if ("visible_state_diff".equals(observation.kind()) || "server_projection_diff".equals(observation.kind())) {
                Map<String, JsonElement> stateTarget = "server_projection_diff".equals(observation.kind()) ? serverState : visibleState;
                TraceParser.object(fields, "changes").entrySet().forEach(e -> stateTarget.put(e.getKey(), e.getValue().getAsJsonObject().get("after")));
                if (stateTarget.size() > 256) {
                    stateTarget.clear();
                    if (!globalIssues.contains("state_context_budget_exhausted")) globalIssues.add("state_context_budget_exhausted");
                }
                if (!config.state()) continue;
            } else if (!"packet".equals(observation.kind())) continue;
            String direction = TraceParser.string(fields, "direction", "");
            boolean upstream = "C2S".equals(direction);
            if (upstream && !config.upstream()) continue;
            if ("packet".equals(observation.kind()) && !Set.of("C2S", "S2C").contains(direction)) {
                links.add(new Link(observation.evidenceId(), List.of(), "UNKNOWN_DIRECTION", "unknown", signature(observation), List.of())); continue;
            }
            List<Integer> candidates = new ArrayList<>(); List<Long> offsets = new ArrayList<>();
            boolean rejected = false;
            for (int i = 0; i < actions.size(); i++) {
                SemanticAction action = actions.get(i);
                if (action.elapsedNs() < 0 || observation.elapsedNs() < 0) continue;
                long offset = observation.elapsedNs() - action.elapsedNs();
                if (offset < -config.windowNs() || offset > config.windowNs()) continue;
                // Upstream evidence may precede/follow a semantic marker; downstream output must follow the action.
                if (!upstream && offset < 0) continue;
                if (config.eventConstraints() && !plausible(action.action(), observation)) { rejected = true; continue; }
                candidates.add(i); offsets.add(offset);
            }
            String status = observation.elapsedNs() < 0 ? "UNKNOWN_TIMING" : candidates.isEmpty() ? (rejected ? "UNMATCHED_EVENT_CONSTRAINT" : "UNMATCHED") : candidates.size() > 1 ? "AMBIGUOUS" : "TEMPORAL_ASSOCIATION_NOT_CAUSAL";
            String sig = signature(observation);
            boolean outsideScope = "packet".equals(observation.kind()) && "unknown_packet".equals(TraceParser.string(fields, "packet_id", "unknown_packet"));
            boolean emptyProjection = ("visible_state_diff".equals(observation.kind()) || "server_projection_diff".equals(observation.kind())) && TraceParser.object(fields, "changes").isEmpty();
            String role = outsideScope ? "outside_whitelisted_prediction_scope" : upstream ? "upstream_support" : "client_observed_output";
            if (outsideScope) status = "OUTSIDE_SCOPE_UNKNOWN_PACKET_TYPE_NOT_PREDICTED";
            links.add(new Link(observation.evidenceId(), candidates.stream().map(i -> actions.get(i).id()).toList(), status, role, sig, offsets));
            for (int candidate : candidates) {
                MutableAction target = mutable.get(candidate);
                target.refs.add(observation.evidenceId());
                if (outsideScope) continue; // Retained evidence, never a guessed matching output or full-behavior claim.
                if (emptyProjection) target.issues.add("unknown_output_projection");
                if (candidates.size() > 1) target.issues.add("ambiguous_temporal_association");
                else if (upstream) {
                    if (TraceParser.string(fields, "action", "unknown").equals(target.action.action())) {
                        JsonObject support = TraceParser.sanitizeContext(fields);
                        support.remove("sequence"); support.remove("revision"); support.remove("client_tick");
                        target.context.add("upstream_action_context", support);
                    }
                } else target.outputs.add(sig);
            }
        }
        List<ActionEvidence> result = new ArrayList<>();
        for (MutableAction action : mutable) {
            if (action.action.elapsedNs() < 0) action.issues.add("unknown_action_timing");
            if ("unknown".equals(action.action.action())) action.issues.add("unknown_action");
            if (session.endElapsedNs() < 0 || action.action.elapsedNs() >= 0 && session.endElapsedNs() - action.action.elapsedNs() < config.windowNs()) action.issues.add("right_censored_output_window");
            // Stable ordered multiset: repetition is observable and not deduplicated.
            result.add(new ActionEvidence(action.action, action.context, action.outputs, action.refs, List.copyOf(action.issues), eventCandidates(action.action.action())));
        }
        return new Association(session.id(), result, links, globalIssues, config);
    }
    private static boolean before(SemanticAction action, Observation observation) {
        return action.elapsedNs() >= 0 && observation.elapsedNs() >= 0 && action.elapsedNs() <= observation.elapsedNs();
    }
    public static List<SemanticAction> actions(Session session, int limit) {
        boolean explicit = session.observations().stream().anyMatch(o -> "semantic_action".equals(o.kind()));
        List<SemanticAction> result = new ArrayList<>();
        for (Observation observation : session.observations()) {
            JsonObject fields = observation.fields();
            boolean semantic = "semantic_action".equals(observation.kind());
            if (!semantic && (explicit || !"packet".equals(observation.kind()) || !"C2S".equals(TraceParser.string(fields, "direction", "")) || !fields.has("action"))) continue;
            if (result.size() >= limit) break;
            JsonObject context = semantic ? TraceParser.object(fields, "context") : TraceParser.sanitizeContext(fields);
            context.remove("sequence"); context.remove("revision"); context.remove("client_tick");
            result.add(new SemanticAction(session.id() + ":a" + (result.size() + 1), observation.evidenceId(), observation.elapsedNs(), TraceParser.integer(fields, "client_tick", -1), TraceParser.safeAction(TraceParser.string(fields, "action", "unknown")), context, semantic ? "explicit_semantic_action" : "inferred_from_upstream_packet_not_user_intent"));
        }
        return result;
    }
    public static List<String> eventCandidates(String action) {
        return switch (action) {
            case "use_item", "use_block" -> List.of("org.bukkit.event.player.PlayerInteractEvent", "other_or_no_spigot_event");
            case "click_slot" -> List.of("org.bukkit.event.inventory.InventoryClickEvent", "org.bukkit.event.inventory.InventoryDragEvent", "other_or_no_spigot_event");
            case "swing" -> List.of("org.bukkit.event.player.PlayerAnimationEvent", "other_or_no_spigot_event");
            case "interact_entity" -> List.of("org.bukkit.event.player.PlayerInteractEntityEvent", "org.bukkit.event.player.PlayerInteractAtEntityEvent", "other_or_no_spigot_event");
            case "attack_entity" -> List.of("org.bukkit.event.entity.EntityDamageByEntityEvent", "other_or_no_spigot_event");
            case "break_block" -> List.of("org.bukkit.event.block.BlockBreakEvent", "org.bukkit.event.block.BlockDamageEvent", "other_or_no_spigot_event");
            case "drop_item" -> List.of("org.bukkit.event.player.PlayerDropItemEvent", "other_or_no_spigot_event");
            case "move", "jump" -> List.of("org.bukkit.event.player.PlayerMoveEvent", "other_or_no_spigot_event");
            case "close_screen" -> List.of("org.bukkit.event.inventory.InventoryCloseEvent", "other_or_no_spigot_event");
            default -> List.of("unknown_event_family", "other_or_no_spigot_event");
        };
    }
    private static boolean plausible(String action, Observation observation) {
        if ("visible_state_diff".equals(observation.kind())) return true;
        JsonObject fields = observation.fields();
        if ("C2S".equals(TraceParser.string(fields, "direction", ""))) return action.equals(TraceParser.string(fields, "action", "unknown"));
        return true; // No downstream evidence is excluded by speculative event families; without server truth exclusion accuracy is unknowable.
    }
    public static String signature(Observation observation) {
        JsonObject normalized = observation.fields();
        for (String key : List.of("client_tick", "sequence", "revision", "source")) normalized.remove(key);
        return observation.kind() + ":" + canonical(ObservationAbstraction.apply(normalized));
    }
    public static String canonical(JsonElement element) {
        if (element == null || element.isJsonNull()) return "null";
        if (element.isJsonArray()) { List<String> values = new ArrayList<>(); element.getAsJsonArray().forEach(v -> values.add(canonical(v))); return "[" + String.join(",", values) + "]"; }
        if (element.isJsonObject()) { List<String> values = new ArrayList<>(); new TreeMap<>(element.getAsJsonObject().asMap()).forEach((k, v) -> values.add(new JsonPrimitive(k) + ":" + canonical(v))); return "{" + String.join(",", values) + "}"; }
        return element.toString();
    }
    private static final class MutableAction {
        final SemanticAction action; final JsonObject context; final List<String> outputs = new ArrayList<>(), refs = new ArrayList<>(); final Set<String> issues = new LinkedHashSet<>();
        MutableAction(SemanticAction action) { this.action = action; context = action.context(); refs.add(action.evidenceId()); }
    }
}
