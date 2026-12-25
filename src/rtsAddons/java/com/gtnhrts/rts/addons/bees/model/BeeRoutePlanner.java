package com.gtnhrts.rts.addons.bees.model;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Deterministic, bounded route planner over an immutable {@link BeeCatalog}.
 *
 * <p>Initial female capability comes only from actionable observed PRINCESS units and initial male
 * capability only from actionable DRONE units. A rule {@code parentA + parentB -> child} is
 * usable in either orientation (princess of one parent, drone of the other); a rule is only
 * considered when it is declared by the catalog and no condition is VIOLATED. The child is added
 * as a planned future breeding species for both roles; planning never claims an offspring exists
 * and never uses source probabilities as certainty.</p>
 *
 * <p>Search order ranks fewer steps first, then more known (OBSERVED) conditions / fewer uncertain
 * conditions, then a stable lexicographic rule-id key. Cycles are cut by never expanding a state
 * whose species/role sets were already reached at an equal or better rank.</p>
 */
public final class BeeRoutePlanner {

    public static final int DEFAULT_MAX_DEPTH = 8;
    public static final int DEFAULT_MAX_NODES = 512;
    public static final int DEFAULT_MAX_ROUTES = 16;

    /** Hard search limits; all values must be positive and are bounded to protect the main thread. */
    public record Limits(int maxDepth, int maxNodes, int maxRoutes) {

        public Limits {
            if (maxDepth < 1 || maxDepth > 64) {
                throw new IllegalArgumentException("maxDepth must be in [1, 64]");
            }
            if (maxNodes < 1 || maxNodes > 100_000) {
                throw new IllegalArgumentException("maxNodes must be in [1, 100000]");
            }
            if (maxRoutes < 1 || maxRoutes > 256) {
                throw new IllegalArgumentException("maxRoutes must be in [1, 256]");
            }
        }

        public static Limits defaults() {
            return new Limits(DEFAULT_MAX_DEPTH, DEFAULT_MAX_NODES, DEFAULT_MAX_ROUTES);
        }
    }

    private BeeRoutePlanner() {
    }

    public static BeeRoute plan(BeeCatalog catalog, BeeStock stock, BeeSpeciesId target, BeeSourcePolicy policy) {
        return plan(catalog, stock, target, policy, Limits.defaults());
    }

    public static BeeRoute plan(BeeCatalog catalog, BeeStock stock, BeeSpeciesId target,
            BeeSourcePolicy policy, Limits limits) {
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(stock, "stock");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(limits, "limits");

        List<BeeDiagnostic> diagnostics = new ArrayList<>(catalog.diagnostics());
        boolean ignoredUnknown = false;
        for (BeeUnit unit : stock.actionableUnits()) {
            if (unit.species() == null || !catalog.knowsSpecies(unit.species())) {
                ignoredUnknown = true;
            }
        }
        if (ignoredUnknown) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.IDENTITY_UNKNOWN, "stockUnknownSpeciesIgnored"));
        }

        if (!catalog.usable()) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.NO_ROUTE, "catalogUnavailable"));
            return BeeRoute.notFound(target, List.of("catalogUnavailable:" + catalog.status().name()),
                    List.of(), catalog.sourceVersions(), catalog.version(), diagnostics);
        }
        if (!catalog.knowsSpecies(target)) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.IDENTITY_UNKNOWN, "targetSpeciesUnknown"));
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.NO_ROUTE, "unknownTarget"));
            return BeeRoute.notFound(target, List.of("unknownTarget:" + target.canonical()),
                    List.of(), catalog.sourceVersions(), catalog.version(), diagnostics);
        }

        List<String> baseUncertainties = new ArrayList<>();
        if (catalog.status() == BeeDiagnostics.SourceStatus.PARTIAL) {
            baseUncertainties.add("catalogPartial");
        }

        boolean targetOwned = false;
        for (BeeUnit unit : stock.actionableUnits()) {
            if (target.equals(unit.species())) {
                targetOwned = true;
                break;
            }
        }
        if (targetOwned) {
            return BeeRoute.found(target, List.of(), baseUncertainties, catalog.sourceVersions(),
                    catalog.version(), true, diagnostics);
        }

        TreeSet<BeeSpeciesId> initialPrincess = new TreeSet<>();
        TreeSet<BeeSpeciesId> initialDrone = new TreeSet<>();
        for (BeeUnit unit : stock.actionableUnits()) {
            if (unit.species() == null || !catalog.knowsSpecies(unit.species())) {
                continue;
            }
            if (unit.kind() == BeeUnitKind.PRINCESS) {
                initialPrincess.add(unit.species());
            } else if (unit.kind() == BeeUnitKind.DRONE) {
                initialDrone.add(unit.species());
            }
        }

        List<PreparedRule> usableRules = new ArrayList<>();
        for (BeeMutationRule rule : catalog.rules()) {
            if (!rule.hasViolatedCondition()) {
                usableRules.add(new PreparedRule(rule, BeeRouteStep.fromRule(rule)));
            }
        }
        usableRules.sort(Comparator.comparing((PreparedRule prepared) -> prepared.step().ruleSignature())
                .thenComparing((PreparedRule prepared) -> prepared.rule().signature()));

        Node start = new Node(initialPrincess, initialDrone, List.of(), 0, 0, 0, "");
        Map<String, Node> bestByState = new HashMap<>();
        bestByState.put(stateKey(initialPrincess, initialDrone), start);
        List<Node> frontier = new ArrayList<>();
        frontier.add(start);
        int depth = 0;
        int expanded = 0;
        boolean budgetExhausted = false;
        while (!frontier.isEmpty() && depth <= limits.maxDepth()) {
            List<Node> next = new ArrayList<>();
            List<Node> goals = new ArrayList<>();
            for (Node node : frontier) {
                if (node.princess.contains(target) || node.drone.contains(target)) {
                    goals.add(node);
                    if (goals.size() > limits.maxRoutes()) {
                        goals.sort(BeeRoutePlanner::comparePlan);
                        goals.remove(goals.size() - 1);
                    }
                    continue;
                }
                if (depth >= limits.maxDepth()) {
                    continue;
                }
                if (expanded >= limits.maxNodes()) {
                    budgetExhausted = true;
                    break;
                }
                expanded++;
                for (PreparedRule prepared : usableRules) {
                    if (!canApply(prepared.rule(), node)) {
                        continue;
                    }
                    BeeSpeciesId child = prepared.rule().child();
                    if (node.princess.contains(child) && node.drone.contains(child)) {
                        continue;
                    }
                    TreeSet<BeeSpeciesId> newPrincess = new TreeSet<>(node.princess);
                    TreeSet<BeeSpeciesId> newDrone = new TreeSet<>(node.drone);
                    newPrincess.add(child);
                    newDrone.add(child);
                    List<BeeRouteStep> newSteps = new ArrayList<>(node.steps);
                    newSteps.add(prepared.step());
                    int childDepth = depth + 1;
                    if (childDepth > limits.maxDepth()) {
                        continue;
                    }
                    Node candidate = new Node(newPrincess, newDrone, newSteps, childDepth,
                            node.uncertainConditions + (int) prepared.step().uncertainConditionCount(),
                            node.knownConditions + prepared.step().knownConditionCount(),
                            node.planKey.isEmpty() ? prepared.step().ruleSignature()
                                    : node.planKey + ">" + prepared.step().ruleSignature());
                    String key = stateKey(newPrincess, newDrone);
                    Node existing = bestByState.get(key);
                    if (existing != null) {
                        if (existing.depth < candidate.depth || comparePlan(candidate, existing) >= 0) {
                            continue;
                        }
                    } else if (bestByState.size() >= limits.maxNodes) {
                        budgetExhausted = true;
                        continue;
                    }
                    bestByState.put(key, candidate);
                    next.add(candidate);
                }
            }
            if (!goals.isEmpty()) {
                goals.sort(BeeRoutePlanner::comparePlan);
                Node best = goals.get(0);
                return buildFoundRoute(catalog, stock, target, policy, best, diagnostics, baseUncertainties);
            }
            frontier = next;
            depth++;
        }
        return buildNotFoundRoute(catalog, target, initialPrincess, initialDrone, usableRules,
                budgetExhausted, diagnostics, baseUncertainties);
    }

    private static boolean canApply(BeeMutationRule rule, Node node) {
        BeeSpeciesId a = rule.parentA();
        BeeSpeciesId b = rule.parentB();
        return (node.princess.contains(a) && node.drone.contains(b))
                || (node.princess.contains(b) && node.drone.contains(a));
    }

    private static String stateKey(TreeSet<BeeSpeciesId> princess, TreeSet<BeeSpeciesId> drone) {
        StringBuilder key = new StringBuilder();
        for (BeeSpeciesId id : princess) {
            key.append(id.canonical()).append(',');
        }
        key.append('|');
        for (BeeSpeciesId id : drone) {
            key.append(id.canonical()).append(',');
        }
        return key.toString();
    }

    private static int comparePlan(Node left, Node right) {
        int byDepth = Integer.compare(left.depth, right.depth);
        if (byDepth != 0) {
            return byDepth;
        }
        int byUncertainConditions = Integer.compare(left.uncertainConditions, right.uncertainConditions);
        if (byUncertainConditions != 0) {
            return byUncertainConditions;
        }
        int byKnownConditions = Integer.compare(right.knownConditions, left.knownConditions);
        if (byKnownConditions != 0) {
            return byKnownConditions;
        }
        return left.planKey.compareTo(right.planKey);
    }

    private static BeeRoute buildFoundRoute(BeeCatalog catalog, BeeStock stock, BeeSpeciesId target,
            BeeSourcePolicy policy, Node best, List<BeeDiagnostic> diagnostics, List<String> baseUncertainties) {
        List<String> uncertainties = new ArrayList<>(baseUncertainties);
        boolean anyUncertainStep = false;
        for (BeeRouteStep step : best.steps) {
            if (step.uncertain()) {
                anyUncertainStep = true;
                for (String key : step.uncertainConditionKeys()) {
                    uncertainties.add("condition:" + key);
                }
            }
        }
        if (anyUncertainStep) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.RULE_INCOMPLETE, "routeConditionsIncomplete"));
        }
        BeeRoute route = BeeRoute.found(target, best.steps, uncertainties, catalog.sourceVersions(),
                catalog.version(), false, diagnostics);
        BeeSourceGuard.GuardResult guard = BeeSourceGuard.check(route, stock, policy);
        if (guard.decision() != BeeSourceGuard.Decision.ALLOW) {
            List<String> guardedUncertainties = new ArrayList<>(uncertainties);
            for (String reason : guard.reasons()) {
                guardedUncertainties.add("guard:" + reason);
            }
            List<BeeDiagnostic> guardedDiagnostics = new ArrayList<>(diagnostics);
            for (String reason : guard.reasons()) {
                if (reason.startsWith(BeeDiagnostics.LAST_SOURCE_PROTECTED)) {
                    guardedDiagnostics.add(BeeDiagnostics.of(BeeDiagnostics.LAST_SOURCE_PROTECTED,
                            "routeWouldExhaustProtectedSource"));
                    break;
                }
            }
            return BeeRoute.found(target, best.steps, guardedUncertainties, catalog.sourceVersions(),
                    catalog.version(), false, guardedDiagnostics);
        }
        return route;
    }

    private static BeeRoute buildNotFoundRoute(BeeCatalog catalog, BeeSpeciesId target,
            TreeSet<BeeSpeciesId> initialPrincess, TreeSet<BeeSpeciesId> initialDrone,
            List<PreparedRule> usableRules, boolean budgetExhausted, List<BeeDiagnostic> diagnostics,
            List<String> baseUncertainties) {
        TreeSet<BeeSpeciesId> closurePrincess = new TreeSet<>(initialPrincess);
        TreeSet<BeeSpeciesId> closureDrone = new TreeSet<>(initialDrone);
        int rounds = 0;
        int maxRounds = catalog.species().size() * 2 + 2;
        boolean changed = true;
        while (changed && rounds++ < maxRounds) {
            changed = false;
            for (PreparedRule prepared : usableRules) {
                BeeMutationRule rule = prepared.rule();
                boolean applies = (closurePrincess.contains(rule.parentA()) && closureDrone.contains(rule.parentB()))
                        || (closurePrincess.contains(rule.parentB()) && closureDrone.contains(rule.parentA()));
                if (applies) {
                    changed |= closurePrincess.add(rule.child());
                    changed |= closureDrone.add(rule.child());
                }
            }
        }
        List<String> missing = new ArrayList<>();
        List<String> uncertainties = new ArrayList<>(baseUncertainties);
        List<BeeMutationRule> declared = catalog.rulesProducing(target);
        List<BeeMutationRule> usableForTarget = new ArrayList<>();
        for (BeeMutationRule rule : declared) {
            if (rule.hasViolatedCondition()) {
                missing.add("ruleConditionsViolated:" + rule.signature());
            } else {
                usableForTarget.add(rule);
            }
        }
        if (declared.isEmpty()) {
            missing.add("missingRule:" + target.canonical());
        } else if (usableForTarget.isEmpty()) {
            missing.add("noUsableRule:" + target.canonical());
        } else {
            boolean feasible = false;
            for (BeeMutationRule rule : usableForTarget) {
                BeeSpeciesId a = rule.parentA();
                BeeSpeciesId b = rule.parentB();
                boolean forward = closurePrincess.contains(a) && closureDrone.contains(b);
                boolean reverse = closurePrincess.contains(b) && closureDrone.contains(a);
                if (forward || reverse) {
                    feasible = true;
                    continue;
                }
                if (!closurePrincess.contains(a)) {
                    missing.add("missingPrincess:" + a.canonical());
                }
                if (!closureDrone.contains(b)) {
                    missing.add("missingDrone:" + b.canonical());
                }
                if (!closurePrincess.contains(b)) {
                    missing.add("missingPrincess:" + b.canonical());
                }
                if (!closureDrone.contains(a)) {
                    missing.add("missingDrone:" + a.canonical());
                }
                for (BeeMutationRule.Condition condition : rule.conditions()) {
                    if (condition.uncertain()) {
                        uncertainties.add("condition:" + condition.key());
                    }
                }
            }
            if (feasible || closurePrincess.contains(target) || closureDrone.contains(target)) {
                missing.add("searchLimitReached");
            }
        }
        boolean anyUncertainRule = false;
        for (BeeMutationRule rule : usableForTarget) {
            if (!rule.conditionsSatisfied()) {
                anyUncertainRule = true;
            }
        }
        if (anyUncertainRule) {
            diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.RULE_INCOMPLETE, "targetRuleConditionsIncomplete"));
        }
        if (budgetExhausted) {
            uncertainties.add("searchBudgetExhausted");
        }
        if (missing.isEmpty()) {
            missing.add("missingRule:" + target.canonical());
        }
        diagnostics.add(BeeDiagnostics.of(BeeDiagnostics.NO_ROUTE, "noFeasibleRoute"));
        return BeeRoute.notFound(target, missing, uncertainties, catalog.sourceVersions(),
                catalog.version(), diagnostics);
    }

    private record PreparedRule(BeeMutationRule rule, BeeRouteStep step) {
    }

    private static final class Node {
        final TreeSet<BeeSpeciesId> princess;
        final TreeSet<BeeSpeciesId> drone;
        final List<BeeRouteStep> steps;
        final int depth;
        final int uncertainConditions;
        final int knownConditions;
        final String planKey;

        Node(TreeSet<BeeSpeciesId> princess, TreeSet<BeeSpeciesId> drone, List<BeeRouteStep> steps,
                int depth, int uncertainConditions, int knownConditions, String planKey) {
            this.princess = princess;
            this.drone = drone;
            this.steps = steps;
            this.depth = depth;
            this.uncertainConditions = uncertainConditions;
            this.knownConditions = knownConditions;
            this.planKey = planKey;
        }
    }
}
