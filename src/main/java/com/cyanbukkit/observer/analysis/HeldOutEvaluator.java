package com.cyanbukkit.observer.analysis;

import java.util.*;
import static com.cyanbukkit.observer.analysis.TraceData.*;
import static com.cyanbukkit.observer.analysis.EvidenceAnalyzer.*;

/** Strict session-level holdout. Abstentions and ambiguous examples remain in the denominator. */
public final class HeldOutEvaluator {
    public record Example(String sessionId, String actionId, boolean predicted, boolean matched,
                          String reason, List<String> expectedOutputs, List<String> predictedOutputs,
                          List<String> evidenceRefs) {
        public Example { expectedOutputs = List.copyOf(expectedOutputs); predictedOutputs = List.copyOf(predictedOutputs); evidenceRefs = List.copyOf(evidenceRefs); }
    }
    public record Metrics(String status, int totalActions, int predictions, int matchedOutputs,
                          int abstentions, int unscorableActions, int totalSessions, int matchedSessions,
                          Double bcr, Double sessionBcr, Double actionOutputMatch, Double coverage,
                          Double outputMatch, Double conditionalOutputMatch, List<String> testSessions,
                          List<Example> examples, List<String> limitations) {
        public Metrics { testSessions = List.copyOf(testSessions); examples = List.copyOf(examples); limitations = List.copyOf(limitations); }
    }
    public Metrics evaluate(BehaviorModel model, List<Session> testSessions) {
        Set<String> seen = new HashSet<>(model.frozen().trainingSessions());
        int total = 0, predicted = 0, matched = 0, unscorable = 0, totalCases = 0, matchedCases = 0;
        List<Example> examples = new ArrayList<>(); List<String> tests = new ArrayList<>();
        EvidenceAnalyzer analyzer = new EvidenceAnalyzer();
        for (Session session : testSessions) {
            if (!seen.add(session.id())) throw new IllegalArgumentException("Training/test or duplicate test session overlap");
            if (!session.complete()) throw new IllegalArgumentException("Held-out sessions must have explicit complete boundaries");
            tests.add(session.id());
            Association association = analyzer.associate(session, model.frozen().config());
            BehaviorModel.Runtime runtime = model.newRuntime();
            int actionsBefore = total, matchesBefore = matched;
            for (ActionEvidence example : association.actions()) {
                total++;
                BehaviorModel.Prediction prediction = runtime.predict(example.action().action(), example.inputContext());
                boolean scorable = session.usableForModel() && association.issues().isEmpty() && example.unambiguous();
                if (!scorable) unscorable++;
                boolean offered = !prediction.abstained() && scorable;
                boolean match = offered && example.outputs().equals(prediction.outputs());
                if (offered) predicted++;
                if (match) matched++;
                examples.add(new Example(session.id(), example.action().id(), offered, match,
                        !scorable ? "AMBIGUOUS_OR_LOW_QUALITY_TEST_EVIDENCE" : prediction.reason(), example.outputs(), offered ? prediction.outputs() : List.of(), example.evidenceRefs()));
            }
            boolean explicit = session.observations().stream().anyMatch(o -> "semantic_action".equals(o.kind()));
            long actual = session.observations().stream().filter(o -> explicit ? "semantic_action".equals(o.kind()) : "packet".equals(o.kind()) && "C2S".equals(TraceParser.string(o.fields(), "direction", "")) && o.fields().has("action")).count();
            int excess = (int) Math.max(0, actual - association.actions().size());
            total += excess; unscorable += excess; // Bounded-away actions do not disappear from denominator.
            if (actual > 0) {
                totalCases++;
                if (session.usableForModel() && association.issues().isEmpty() && matched - matchesBefore == total - actionsBefore) matchedCases++;
            }
        }
        return new Metrics(total == 0 ? "NOT_RUN_NO_HELD_OUT_ACTIONS" : "HELD_OUT_SESSION_OBSERVABLE_EVALUATION",
                total, predicted, matched, total - predicted, unscorable, totalCases, matchedCases,
                ratio(matchedCases, totalCases), ratio(matchedCases, totalCases), ratio(matched, total), ratio(predicted, total), ratio(matched, total), ratio(matched, predicted), tests, examples,
                List.of("BCR and sessionBcr = wholly matched held-out sessions / all complete held-out sessions with actions; one abstention, mismatch, ambiguous action or low-quality case makes the entire session fail. Empty no-action sessions are not behavior test cases.",
                        "actionOutputMatch = exact ordered observable-output matches / all held-out semantic actions; abstentions and unscorable actions remain in this denominator.",
                        "coverage = non-abstaining scorable predictions / all held-out actions; outputMatch uses the same full denominator, conditionalOutputMatch is separately labeled.",
                        "Case success is exact ordered abstracted whitelisted client-output signature match, not a full postcondition. Unknown packet types are retained outside prediction scope and not wildcard matches; no server-event labels, source recovery, hidden-state equivalence, real-world performance or causality is established.",
                        "Upstream support is input evidence, visible pre-state uses only earlier observations, and expected downstream outputs are never provided to runtime prediction."));
    }
    private static Double ratio(int numerator, int denominator) { return denominator == 0 ? null : (double) numerator / denominator; }
}
