package com.gtnhrts.rts.addons.research.thaum;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Independent replay check for a solver plan. It re-applies every move from the original
 * observation, checks the explicit recipe/adjacency evidence and proves the target component
 * is connected. A failure is reported as a token list, never as an exception backtrace.
 */
public final class ResearchPlanVerifier {
    public record Verification(boolean valid, List<String> violations, int placements, int combinations,
            int finalPoolTotal, ResearchObservation finalObservation) {
        public Verification {
            violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
            if (valid && (finalObservation == null || !violations.isEmpty()))
                throw new IllegalArgumentException("valid verification needs final observation and no violations");
        }
    }

    private ResearchPlanVerifier() { }

    public static Verification verify(ResearchObservation observation, ResearchPlan plan) {
        List<String> violations = new ArrayList<>();
        if (observation == null) { violations.add("observation.missing"); return failed(violations); }
        if (plan == null) { violations.add("plan.missing"); return failed(violations); }
        if (!plan.actionable()) { violations.add("plan.notActionable"); return failed(violations); }
        if (observation.state() != ResearchInterfaceState.READY || observation.paper() == null || observation.rules() == null) {
            violations.add("observation.notReady");
            return failed(violations);
        }
        ResearchRules rules = observation.rules();
        if (!ResearchRules.SUPPORTED_PROFILE.equals(rules.profile()) || !observation.paper().rulesProfile().equals(rules.profile())) {
            violations.add("rules.unsupported");
            return failed(violations);
        }
        if (!rules.evidenceComplete()) {
            violations.add("rules.incomplete");
            return failed(violations);
        }
        for (String key : observation.paper().aspects().keySet()) if (!rules.known(key)) violations.add("aspect.unknown");
        for (ResearchNode node : observation.paper().nodes())
            if (node.occupied() && !rules.known(node.aspectId())) violations.add("aspect.unknown");
        if (!violations.isEmpty()) return failed(violations);
        ResearchObservation current = observation;
        int placements = 0, combinations = 0;
        if (plan.status() == ResearchPlanStatus.COMPLETE) {
            if (!isGoalConnected(current.paper(), current.rules())) violations.add("goal.not.connected");
        } else {
            if (plan.moves().isEmpty()) violations.add("plan.no.moves");
            for (int index = 0; index < plan.moves().size(); index++) {
                if (isGoalConnected(current.paper(), current.rules())) {
                    violations.add("goal.reached.before.end");
                    break;
                }
                ResearchMove move = plan.moves().get(index);
                try {
                    current = ResearchModel.apply(current, move);
                } catch (RuntimeException invalid) {
                    violations.add("move." + index + ".illegal");
                    break;
                }
                if (move.kind() == ResearchMove.Kind.PLACE) placements++; else combinations++;
            }
            if (violations.isEmpty() && !isGoalConnected(current.paper(), current.rules()))
                violations.add("goal.not.connected");
        }
        if (!violations.isEmpty()) return new Verification(false, violations, placements, combinations, 0, null);
        int total = 0;
        for (Integer count : current.paper().aspects().values()) total = Math.addExact(total, count);
        return new Verification(true, List.of(), placements, combinations, total, current);
    }

    private static Verification failed(List<String> violations) {
        return new Verification(false, violations, 0, 0, 0, null);
    }

    public static boolean isGoalConnected(ResearchPaper paper, ResearchRules rules) {
        return isGoalConnected(paper, rules, paper.occupiedAspects());
    }

    static boolean isGoalConnected(ResearchPaper paper, ResearchRules rules, Map<ResearchPos, String> board) {
        Objects.requireNonNull(paper, "paper");
        Objects.requireNonNull(rules, "rules");
        Objects.requireNonNull(board, "board");
        Set<ResearchPos> required = paper.target().requiredPositions();
        if (required.size() <= 1) {
            for (ResearchPos pos : required) if (!board.containsKey(pos)) return false;
            return true;
        }
        Map<ResearchPos, List<ResearchPos>> adjacency = new HashMap<>();
        for (ResearchLink link : paper.links()) {
            adjacency.computeIfAbsent(link.a(), ignored -> new ArrayList<>()).add(link.b());
            adjacency.computeIfAbsent(link.b(), ignored -> new ArrayList<>()).add(link.a());
        }
        ResearchPos start = required.iterator().next();
        if (!board.containsKey(start)) return false;
        Set<ResearchPos> visited = new HashSet<>();
        ArrayDeque<ResearchPos> queue = new ArrayDeque<>();
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty()) {
            ResearchPos here = queue.removeFirst();
            String hereAspect = board.get(here);
            for (ResearchPos there : adjacency.getOrDefault(here, Collections.emptyList())) {
                if (visited.contains(there) || !board.containsKey(there)) continue;
                if (!rules.compatible(hereAspect, board.get(there))) continue;
                visited.add(there);
                queue.addLast(there);
            }
        }
        return visited.containsAll(required);
    }
}
