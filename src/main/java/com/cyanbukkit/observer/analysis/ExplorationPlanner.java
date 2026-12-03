package com.cyanbukkit.observer.analysis;

import java.util.*;

/** Recommendations only: no packet replay, commands, socket access, or automatic actions. */
public final class ExplorationPlanner {
    public record Budget(int maximumRecommendations, int maximumManualActions, long maximumWaitMs) {
        public Budget { if (maximumRecommendations < 0 || maximumRecommendations > 32 || maximumManualActions < 0 || maximumManualActions > 128 || maximumWaitMs < 0 || maximumWaitMs > 600_000) throw new IllegalArgumentException("Invalid exploration budget"); }
        public static Budget defaults() { return new Budget(6, 12, 20_000); }
    }
    public record Recommendation(String id, String purpose, String manualProcedure, int actionCost,
                                 long waitCostMs, List<String> evidenceRefs, String priorityReason) {
        public Recommendation { evidenceRefs = List.copyOf(evidenceRefs); }
    }
    public record Plan(Budget budget, int allocatedActions, long allocatedWaitMs,
                       List<Recommendation> recommendations, List<String> restrictions) {
        public Plan { recommendations = List.copyOf(recommendations); restrictions = List.copyOf(restrictions); }
    }
    public Plan recommend(BehaviorModel model, List<EvidenceAnalyzer.Association> associations, Budget budget) {
        List<Recommendation> candidates = new ArrayList<>(); int ordinal = 0;
        for (BehaviorModel.Transition transition : model.frozen().transitions()) {
            if (transition.refusal().isEmpty()) continue;
            String purpose = "CONFLICTING_OBSERVABLE_OUTPUTS".equals(transition.refusal()) ? "Separate conflicting observable outcomes under controlled conditions" : "Obtain independent complete-session support or remove temporal ambiguity";
            candidates.add(new Recommendation("test-" + ++ordinal, purpose,
                    "In an authorized lab, reset to the same declared starting condition. Manually perform " + transition.action() + " in isolation, record its context, and wait for the bounded observation window. Repeat in a separate complete session; do not treat silence as a universal guarantee.",
                    2, 2000, limited(transition.evidenceRefs()), transition.refusal()));
            if (candidates.size() >= 12) break;
        }
        for (EvidenceAnalyzer.Association association : associations) {
            for (EvidenceAnalyzer.Link link : association.links()) {
                if (!link.status().startsWith("UNMATCHED") && !"AMBIGUOUS".equals(link.status()) && !"UNKNOWN_TIMING".equals(link.status())) continue;
                candidates.add(new Recommendation("test-" + ++ordinal, "Disambiguate event timing or background activity",
                        "Record a no-action baseline and then one isolated manual action in a fresh authorized session. Keep each action at least two observation windows apart. Compare retained upstream, decoded server projection, and possibly predicted client-visible state separately.",
                        1, 2000, List.of(link.evidenceId()), link.status()));
                break;
            }
            if (candidates.size() >= 16) break;
        }
        List<String> refs = associations.stream().flatMap(a -> a.actions().stream()).flatMap(a -> a.evidenceRefs().stream()).limit(8).toList();
        candidates.add(new Recommendation("test-" + ++ordinal, "Probe the unobserved repetition/history boundary",
                "In a separate authorized lab session, manually repeat the same menu/item action after a controlled wait and after reopening, changing only one condition at a time. The existing finite model must abstain on unobserved histories; a matching first action cannot distinguish hidden implementations.",
                3, 5000, refs, "UNSEEN_HISTORY_INFORMATION_GAIN_CANDIDATE_NOT_ESTIMATED"));
        candidates.add(new Recommendation("test-" + ++ordinal, "Test context sensitivity without assuming permissions or cooldown internals",
                "With the server owner's permission, compare one explicitly labeled allowed/denied condition or main/off-hand condition in independent sessions. Use manual semantic actions only; labels are experiment conditions, not inferred server truth.",
                2, 2000, refs, "CONTEXT_DOMAIN_BOUNDARY"));
        List<Recommendation> selected = new ArrayList<>(); int actions = 0; long waits = 0;
        for (Recommendation candidate : candidates) {
            if (selected.size() >= budget.maximumRecommendations()) break;
            if (actions + candidate.actionCost() > budget.maximumManualActions() || waits + candidate.waitCostMs() > budget.maximumWaitMs()) continue;
            selected.add(candidate); actions += candidate.actionCost(); waits += candidate.waitCostMs();
        }
        return new Plan(budget, actions, waits, selected,
                List.of("Manual recommendations only; all execution requires the user and server owner's authorization.", "No packet replay, automatic network action, command execution or server scanning.", "Budget is estimated manual-action/wait allocation, not measured utility or guaranteed discrimination.", "Server truth, if separately available to an experimenter, must stay outside the client analyzer and AI transport."));
    }
    private static List<String> limited(List<String> refs) { return refs.stream().limit(12).toList(); }
}
