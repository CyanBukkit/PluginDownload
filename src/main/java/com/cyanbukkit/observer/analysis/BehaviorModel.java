package com.cyanbukkit.observer.analysis;

import com.google.gson.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static com.cyanbukkit.observer.analysis.TraceData.*;
import static com.cyanbukkit.observer.analysis.EvidenceAnalyzer.*;

/** A frozen partial Mealy transducer, not an emulator or recovered server source. */
public final class BehaviorModel {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public record Transition(int fromState, String action, String contextKey, int nextState,
                             List<String> outputs, int sessionSupport, List<String> evidenceRefs,
                             String refusal) {
        public Transition { outputs = List.copyOf(outputs); evidenceRefs = List.copyOf(evidenceRefs); }
    }
    public record Frozen(String schema, Config config, List<String> trainingSessions,
                         List<Transition> transitions, List<String> trainingIssues, String domain) {
        public Frozen { trainingSessions = List.copyOf(trainingSessions); transitions = List.copyOf(transitions); trainingIssues = List.copyOf(trainingIssues); }
    }
    public record Prediction(boolean abstained, String reason, int fromState, int nextState,
                             List<String> outputs, List<String> evidenceRefs, int sessionSupport) {
        public Prediction { outputs = List.copyOf(outputs); evidenceRefs = List.copyOf(evidenceRefs); }
    }
    private final Frozen frozen;
    private final Map<String, Transition> index;
    private final String hash;
    private BehaviorModel(Frozen frozen) {
        this.frozen = frozen;
        Map<String, Transition> built = new HashMap<>();
        for (Transition t : frozen.transitions()) {
            if (built.put(key(t.fromState(), t.action(), t.contextKey()), t) != null) throw new IllegalArgumentException("Duplicate frozen transition");
        }
        index = Map.copyOf(built);
        hash = TraceParser.sha256(EvidenceAnalyzer.canonical(GSON.toJsonTree(frozen)));
    }
    public static BehaviorModel train(List<Session> sessions, Config config) {
        Set<String> ids = new HashSet<>(); List<String> training = new ArrayList<>(), issues = new ArrayList<>();
        TreeMap<String, Bucket> buckets = new TreeMap<>(); int states = 1;
        EvidenceAnalyzer analyzer = new EvidenceAnalyzer();
        for (Session session : sessions) {
            if (!ids.add(session.id())) { issues.add("duplicate_session_excluded:" + session.id()); continue; }
            training.add(session.id()); // Preserve split membership even when quality exclusion prevents fitting.
            if (!session.usableForModel()) { issues.add("incomplete_or_low_quality_session_excluded:" + session.id()); continue; }
            Association association = analyzer.associate(session, config);
            if (!association.issues().isEmpty()) { issues.add("bounded_association_limit:" + session.id()); continue; }
            int state = 0;
            for (ActionEvidence example : association.actions()) {
                String context = contextKey(example.inputContext());
                String lookup = key(state, example.action().action(), context);
                Bucket bucket = buckets.get(lookup);
                if (bucket == null) {
                    if (states >= config.maximumStates() || buckets.size() >= config.maximumStates()) { issues.add("state_or_transition_budget_exhausted"); break; }
                    bucket = new Bucket(state, example.action().action(), context, config.state() ? states++ : 0);
                    buckets.put(lookup, bucket);
                }
                bucket.sessions.add(session.id()); bucket.refs.addAll(example.evidenceRefs());
                if (!example.unambiguous()) bucket.refusals.addAll(example.issues());
                else {
                    String outputKey = GSON.toJson(example.outputs());
                    bucket.variants.putIfAbsent(outputKey, example.outputs());
                }
                state = bucket.next;
            }
        }
        List<Transition> transitions = new ArrayList<>();
        for (Bucket bucket : buckets.values()) {
            String refusal = !bucket.refusals.isEmpty() ? "AMBIGUOUS_OR_INCOMPLETE_TRAINING_EVIDENCE" : bucket.variants.size() != 1 ? "CONFLICTING_OBSERVABLE_OUTPUTS" : bucket.sessions.size() < config.minimumSessionSupport() ? "INSUFFICIENT_INDEPENDENT_SESSION_SUPPORT" : "";
            List<String> output = refusal.isEmpty() ? bucket.variants.values().iterator().next() : List.of();
            transitions.add(new Transition(bucket.from, bucket.action, bucket.context, bucket.next, output, bucket.sessions.size(), List.copyOf(bucket.refs), refusal));
        }
        return new BehaviorModel(new Frozen("client-partial-transducer-v1", config, training, transitions, issues,
                "Only observed finite histories, declared abstracted sanitized contexts and bounded whitelisted-output windows; unknown packet types are outside scope, not wildcard matches; no extrapolation to unseen repetitions, server internals, scheduling, source code, permissions or event truth."));
    }
    public Runtime newRuntime() { return new Runtime(); }
    public Frozen frozen() { return frozen; }
    public String hash() { return hash; }
    public void save(Path path) throws IOException { Files.writeString(path, toJson(), StandardCharsets.UTF_8); }
    public String toJson() {
        JsonObject envelope = new JsonObject(); envelope.addProperty("sha256", hash); envelope.add("model", GSON.toJsonTree(frozen)); return GSON.toJson(envelope);
    }
    public static BehaviorModel load(Path path) throws IOException { return fromJson(Files.readString(path, StandardCharsets.UTF_8)); }
    public static BehaviorModel fromJson(String json) {
        if (json.length() > 16 * 1024 * 1024) throw new IllegalArgumentException("Oversized frozen model");
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        Frozen data = GSON.fromJson(root.get("model"), Frozen.class);
        if (data == null || !"client-partial-transducer-v1".equals(data.schema()) || data.config() == null || data.transitions().size() > data.config().maximumStates()) throw new IllegalArgumentException("Invalid frozen model");
        for (Transition t : data.transitions()) {
            if (!TraceParser.safeAction(t.action()).equals(t.action()) || t.fromState() < 0 || t.nextState() < 0 || t.fromState() >= data.config().maximumStates() || t.nextState() >= data.config().maximumStates() || t.sessionSupport() < 0) throw new IllegalArgumentException("Invalid transition domain");
            JsonObject context = JsonParser.parseString(t.contextKey()).getAsJsonObject();
            if (!contextKey(context).equals(t.contextKey())) throw new IllegalArgumentException("Unsafe model context");
            for (String output : t.outputs()) {
                int split = output.indexOf(':');
                if (split < 0) throw new IllegalArgumentException("Invalid model output");
                String kind = output.substring(0, split);
                if (!Set.of("packet", "visible_state_diff", "server_projection_diff").contains(kind)) throw new IllegalArgumentException("Unsupported model output");
                JsonObject fields = JsonParser.parseString(output.substring(split + 1)).getAsJsonObject();
                JsonObject clean = TraceParser.sanitizeFields(kind, fields);
                for (String key : List.of("client_tick", "sequence", "revision", "source")) clean.remove(key);
                if (!canonical(clean).equals(canonical(fields))) throw new IllegalArgumentException("Unsafe model output");
            }
        }
        BehaviorModel model = new BehaviorModel(data);
        if (!model.hash.equals(TraceParser.string(root, "sha256", ""))) throw new IllegalArgumentException("Frozen model hash mismatch");
        return model;
    }
    public static String contextKey(JsonObject input) {
        JsonObject clean = TraceParser.sanitizeContext(input);
        clean.remove("sequence"); clean.remove("revision"); clean.remove("client_tick");
        for (String stateKey : List.of("visible_pre_state", "server_pre_state")) {
          if (input.has(stateKey) && input.get(stateKey).isJsonObject()) {
            JsonObject changes = new JsonObject();
            input.getAsJsonObject(stateKey).entrySet().forEach(e -> { JsonObject pair = new JsonObject(); pair.add("before", JsonNull.INSTANCE); pair.add("after", e.getValue()); changes.add(e.getKey(), pair); });
            JsonObject wrapped = new JsonObject(); wrapped.add("changes", changes);
            JsonObject projected = TraceParser.object(TraceParser.sanitizeFields("visible_state_diff", wrapped), "changes"), state = new JsonObject();
            projected.entrySet().forEach(e -> state.add(e.getKey(), e.getValue().getAsJsonObject().get("after")));
            clean.add(stateKey, state);
          }
        }
        if (input.has("upstream_action_context")) {
            JsonObject support = TraceParser.sanitizeContext(TraceParser.object(input, "upstream_action_context"));
            support.remove("sequence"); support.remove("revision"); support.remove("client_tick");
            clean.add("upstream_action_context", support);
        }
        return canonical(ObservationAbstraction.apply(clean));
    }
    private static String key(int state, String action, String context) { return state + "|" + action + "|" + context; }
    public final class Runtime {
        private int state;
        private boolean unknownHistory;
        public int state() { return state; }
        public void reset() { state = 0; unknownHistory = false; }
        /** Prediction consumes a semantic action and advances model state, without any network operation. */
        public Prediction predict(String action, JsonObject context) {
            int previous = state;
            if (unknownHistory) return abstain("UNSEEN_OR_REFUSED_HISTORY", previous, List.of(), 0);
            Transition transition = index.get(key(state, TraceParser.safeAction(action), contextKey(context)));
            if (transition == null) { unknownHistory = true; return abstain("OUTSIDE_OBSERVED_HISTORY_OR_CONTEXT", previous, List.of(), 0); }
            if (!transition.refusal().isEmpty()) { unknownHistory = true; return abstain(transition.refusal(), previous, transition.evidenceRefs(), transition.sessionSupport()); }
            state = transition.nextState();
            return new Prediction(false, "BOUNDED_OBSERVABLE_PREDICTION_NOT_SERVER_TRUTH", previous, state, transition.outputs(), transition.evidenceRefs(), transition.sessionSupport());
        }
        private Prediction abstain(String reason, int from, List<String> refs, int support) { return new Prediction(true, reason, from, state, List.of(), refs, support); }
    }
    private static final class Bucket {
        final int from, next; final String action, context;
        final Set<String> sessions = new TreeSet<>(), refs = new TreeSet<>(), refusals = new TreeSet<>(); final Map<String, List<String>> variants = new TreeMap<>();
        Bucket(int from, String action, String context, int next) { this.from = from; this.action = action; this.context = context; this.next = next; }
    }
}
