package com.gtnhrts.rts.addons.research.thaum;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;

/**
 * Deterministic state-space solver over only the observed rules.
 *
 * <p>A state is the visible paper plus the available aspect balance. Legal transitions are
 * exactly observed COMBINE recipes and PLACE into a visible empty cell. Both transitions
 * consume one unit of total balance, so the reachable space is finite. Uniform-cost search
 * minimizes table operations; equal-cost paths are ordered by a stable path key.</p>
 */
public final class ResearchSolver {
    private ResearchSolver() { }

    public static ResearchPlan solve(ResearchObservation observation, ResearchBudget budget) {
        return solve(observation, budget, () -> false);
    }

    public static ResearchPlan solve(ResearchObservation observation, ResearchBudget budget, BooleanSupplier cancelled) {
        Objects.requireNonNull(budget, "budget");
        if (observation == null) return failure(ResearchPlanStatus.UNSUPPORTED, "observation.missing", budget, zeroStats());
        if (observation.state() != ResearchInterfaceState.READY || observation.paper() == null || observation.rules() == null)
            return failure(ResearchPlanStatus.UNSUPPORTED, "observation.notReady", budget, zeroStats());
        ResearchRules rules = observation.rules();
        ResearchPaper paper = observation.paper();
        if (!ResearchRules.SUPPORTED_PROFILE.equals(rules.profile()))
            return failure(ResearchPlanStatus.UNSUPPORTED, "profile.unsupported", budget, zeroStats());
        if (!paper.rulesProfile().equals(rules.profile()))
            return failure(ResearchPlanStatus.UNSUPPORTED, "paper.profile.mismatch", budget, zeroStats());
        if (!rules.evidenceComplete())
            return failure(ResearchPlanStatus.NO_PROOF, "rules.incomplete", budget, zeroStats());
        if (!allAspectsKnown(observation))
            return failure(ResearchPlanStatus.UNSUPPORTED, "aspects.unknown", budget, zeroStats());
        if (cancelled != null && isCancelled(cancelled))
            return failure(ResearchPlanStatus.CANCELLED, "cancelled", budget, zeroStats());
        if (ResearchPlanVerifier.isGoalConnected(paper, rules)) {
            ResearchPlan.Stats stats = new ResearchPlan.Stats(0, 1, 0, 0, 0, 0);
            return new ResearchPlan(ResearchPlanStatus.COMPLETE, List.of(), List.of("balance.unchanged",
                    "cost.clicks=0", "goal.alreadyConnected", "rules.profile=" + rules.profile()), List.of(), budget, stats);
        }

        Comparator<Node> order = Comparator.comparingInt((Node node) -> node.clicks)
                .thenComparing(node -> node.pathKey).thenComparing(node -> node.stateKey);
        PriorityQueue<Node> frontier = new PriorityQueue<>(order);
        Map<String, Node> best = new HashMap<>();
        Node initial = new Node(observation, stateKey(observation), "", 0, 0, 0, null, null);
        best.put(initial.stateKey, initial);
        frontier.add(initial);
        int expansions = 0, exploredStates = 1;
        Node deepestExpanded = null;
        Set<String> cuts = new TreeSet<>();
        boolean truncated = false;

        while (!frontier.isEmpty()) {
            if (cancelled != null && isCancelled(cancelled))
                return failure(ResearchPlanStatus.CANCELLED, "cancelled", budget,
                        failureStats(expansions, exploredStates, deepestExpanded));
            if (expansions >= budget.maxExpansions()) {
                truncated = true;
                cuts.add("budget.expansions");
                break;
            }
            Node node = frontier.poll();
            if (best.get(node.stateKey) != node) continue;
            expansions++;
            if (deepestExpanded == null || node.clicks >= deepestExpanded.clicks) deepestExpanded = node;
            if (ResearchPlanVerifier.isGoalConnected(node.observation.paper(), node.observation.rules()))
                return readyPlan(observation, node, budget, expansions, exploredStates, truncated, rules);

            for (ResearchMove move : candidateMoves(node.observation)) {
                int nextClicks = node.clicks + 1;
                if (nextClicks > budget.maxDepth()) { truncated = true; cuts.add("budget.depth"); continue; }
                if (nextClicks > budget.maxClicks()) { truncated = true; cuts.add("budget.clicks"); continue; }
                int nextPlaced = node.placed + (move.kind() == ResearchMove.Kind.PLACE ? 1 : 0);
                int nextCombined = node.combined + (move.kind() == ResearchMove.Kind.COMBINE ? 1 : 0);
                if (nextPlaced > budget.maxPlacedCells()) {
                    truncated = true;
                    cuts.add("budget.placedNodes");
                    continue;
                }
                ResearchObservation next;
                try {
                    next = ResearchModel.apply(node.observation, move);
                } catch (RuntimeException notApplicable) {
                    continue;
                }
                String key = stateKey(next);
                String path = node.pathKey + (node.pathKey.isEmpty() ? "" : "|") + moveToken(move);
                Node child = new Node(next, key, path, nextClicks, nextPlaced, nextCombined, node, move);
                Node previous = best.get(key);
                if (previous == null || child.clicks < previous.clicks
                        || child.clicks == previous.clicks && child.pathKey.compareTo(previous.pathKey) < 0) {
                    best.put(key, child);
                    frontier.add(child);
                }
            }
            exploredStates = best.size();
        }
        ResearchPlan.Stats stats = failureStats(expansions, Math.max(exploredStates, 1), deepestExpanded);
        if (truncated) return failure(ResearchPlanStatus.BUDGET_EXHAUSTED, new ArrayList<>(cuts), budget, stats);
        return failure(ResearchPlanStatus.UNSOLVABLE, List.of("search.exhausted"), budget, stats);
    }

    private static boolean allAspectsKnown(ResearchObservation observation) {
        ResearchRules rules = observation.rules();
        for (String key : observation.paper().aspects().keySet()) if (!rules.known(key)) return false;
        for (ResearchNode node : observation.paper().nodes())
            if (node.occupied() && !rules.known(node.aspectId())) return false;
        return true;
    }

    private static boolean isCancelled(BooleanSupplier cancelled) {
        try {
            return cancelled.getAsBoolean();
        } catch (RuntimeException failure) {
            return true;
        }
    }

    private static List<ResearchMove> candidateMoves(ResearchObservation observation) {
        List<ResearchMove> moves = new ArrayList<>();
        ResearchPaper paper = observation.paper();
        ResearchRules rules = observation.rules();
        Map<String, Integer> pool = paper.aspects();
        for (AspectRecipe recipe : rules.recipes()) {
            int first = pool.getOrDefault(recipe.first(), 0);
            int second = pool.getOrDefault(recipe.second(), 0);
            boolean possible = recipe.first().equals(recipe.second()) ? first >= 2 : first >= 1 && second >= 1;
            if (possible) moves.add(ResearchMove.combine(recipe.first(), recipe.second(), recipe.result()));
        }
        Set<ResearchPos> occupied = new HashSet<>();
        for (ResearchNode node : paper.nodes()) occupied.add(node.pos());
        List<String> known = new ArrayList<>(rules.knownAspects());
        Collections.sort(known);
        for (ResearchPos cell : paper.cells()) {
            if (occupied.contains(cell)) continue;
            for (String aspect : known) if (pool.getOrDefault(aspect, 0) > 0)
                moves.add(ResearchMove.place(aspect, cell));
        }
        return moves;
    }

    private static ResearchPlan readyPlan(ResearchObservation initial, Node goal, ResearchBudget budget,
            int expansions, int exploredStates, boolean truncated, ResearchRules rules) {
        List<ResearchMove> reverse = new ArrayList<>();
        for (Node cursor = goal; cursor.parent != null; cursor = cursor.parent) reverse.add(cursor.move);
        Collections.reverse(reverse);
        ResearchPlan.Stats stats = new ResearchPlan.Stats(expansions, exploredStates, goal.clicks, goal.clicks,
                goal.placed, goal.combined);
        ResearchPlan draft = new ResearchPlan(ResearchPlanStatus.READY, reverse, List.of("draft"), List.of(), budget, stats);
        ResearchPlanVerifier.Verification verification = ResearchPlanVerifier.verify(initial, draft);
        if (!verification.valid())
            return failure(ResearchPlanStatus.NO_PROOF, "internal.verification", budget, stats);
        List<String> proof = List.of(
                "balance.verified",
                "cost.clicks=" + goal.clicks,
                "cost.optimality=" + (truncated ? "bounded-by-budget" : "minimal-within-allowed-actions"),
                "goal.connected",
                "moves.combine=" + goal.combined,
                "moves.place=" + goal.placed,
                "rules.profile=" + rules.profile());
        return new ResearchPlan(ResearchPlanStatus.READY, reverse, proof, List.of(), budget, stats);
    }

    private static ResearchPlan.Stats zeroStats() { return new ResearchPlan.Stats(0, 0, 0, 0, 0, 0); }

    private static ResearchPlan.Stats failureStats(int expansions, int exploredStates, Node deepest) {
        if (deepest == null) return new ResearchPlan.Stats(expansions, exploredStates, 0, 0, 0, 0);
        return new ResearchPlan.Stats(expansions, exploredStates, deepest.clicks, deepest.clicks,
                deepest.placed, deepest.combined);
    }

    private static ResearchPlan failure(ResearchPlanStatus status, String whyNot, ResearchBudget budget, ResearchPlan.Stats stats) {
        return failure(status, List.of(whyNot), budget, stats);
    }

    private static ResearchPlan failure(ResearchPlanStatus status, List<String> whyNot, ResearchBudget budget, ResearchPlan.Stats stats) {
        List<String> reasons = new ArrayList<>(new LinkedHashSet<>(whyNot));
        Collections.sort(reasons);
        if (reasons.isEmpty()) reasons.add("unspecified");
        return new ResearchPlan(status, List.of(), List.of(), reasons, budget, stats);
    }

    private static String stateKey(ResearchObservation observation) {
        ResearchPaper paper = observation.paper();
        StringBuilder key = new StringBuilder();
        for (ResearchNode node : paper.nodes()) {
            key.append(node.pos().q()).append(',').append(node.pos().r()).append(':')
                    .append(node.type()).append(':').append(node.aspectId()).append(':')
                    .append(node.used()).append(';');
        }
        key.append('|');
        for (Map.Entry<String, Integer> entry : paper.aspects().entrySet())
            key.append(entry.getKey()).append('=').append(entry.getValue()).append(',');
        return key.toString();
    }

    private static String moveToken(ResearchMove move) {
        if (move.kind() == ResearchMove.Kind.COMBINE)
            return "C:" + move.firstIngredient() + "+" + move.secondIngredient() + ">" + move.aspect();
        return "P:" + move.aspect() + "@" + move.target().q() + "," + move.target().r();
    }

    private static final class Node {
        final ResearchObservation observation;
        final String stateKey;
        final String pathKey;
        final int clicks;
        final int placed;
        final int combined;
        final Node parent;
        final ResearchMove move;

        Node(ResearchObservation observation, String stateKey, String pathKey, int clicks, int placed,
                int combined, Node parent, ResearchMove move) {
            this.observation = observation;
            this.stateKey = stateKey;
            this.pathKey = pathKey;
            this.clicks = clicks;
            this.placed = placed;
            this.combined = combined;
            this.parent = parent;
            this.move = move;
        }
    }
}
