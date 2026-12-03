package com.cyanbukkit.observer.analysis;

import com.google.gson.JsonObject;
import java.util.List;

/** Sanitized client observations only. IDs are local aliases, never player/session UUIDs. */
public final class TraceData {
    private TraceData() {}
    public record Observation(String evidenceId, long sequence, long elapsedNs, String kind,
                              JsonObject fields) {
        public Observation { fields = fields.deepCopy(); }
        @Override public JsonObject fields() { return fields.deepCopy(); }
    }
    public record Session(String id, List<Observation> observations, boolean complete,
                          List<String> qualityIssues, long endElapsedNs) {
        public Session(String id, List<Observation> observations, boolean complete, List<String> qualityIssues) {
            this(id, observations, complete, qualityIssues, -1);
        }
        public Session { observations = List.copyOf(observations); qualityIssues = List.copyOf(qualityIssues); }
        public boolean usableForModel() { return complete && qualityIssues.isEmpty(); }
    }
    public record Parsed(List<Session> sessions, List<String> warnings) {
        public Parsed { sessions = List.copyOf(sessions); warnings = List.copyOf(warnings); }
    }
    public record SemanticAction(String id, String evidenceId, long elapsedNs, long clientTick,
                                 String action, JsonObject context, String source) {
        public SemanticAction { context = context.deepCopy(); }
        @Override public JsonObject context() { return context.deepCopy(); }
    }
}
