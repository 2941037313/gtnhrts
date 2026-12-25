package com.gtnhrts.rts.addons.crops.plan;

import com.gtnhrts.rts.addons.crops.model.CropCatalog;
import com.gtnhrts.rts.addons.crops.model.CropField;
import com.gtnhrts.rts.addons.crops.model.CropSpecies;
import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import com.gtnhrts.rts.addons.crops.model.CropStats;
import com.gtnhrts.rts.addons.crops.model.MutationRule;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure speculative crop planner. It never reads a world, writes stock, selects a world seed,
 * invents probabilities/species or promises a random outcome. Rounds are ordered attempts to be
 * re-planned by P124 after observing actual results.
 */
public final class CropPlanner {
    private CropPlanner() {
    }

    public static BreedingPlan plan(CropPlanRequest request) {
        Objects.requireNonNull(request, "request");
        CropGoal goal = request.goal();
        CropPolicy policy = request.policy();
        CropCatalog catalog = request.catalog();
        State state = State.from(request.stock());
        List<BreedingRound> rounds = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<CropPlanDiagnostic> diagnostics = new ArrayList<>();
        Set<CropUncertainty> uncertainties = EnumSet.noneOf(CropUncertainty.class);
        CropFieldModel.Selection selection = request.fields().select(catalog, policy);
        diagnostics.addAll(selection.diagnostics());
        int usedNodes = 0;
        int usedRounds = 0;
        int usedFields = 0;
        boolean exhausted = false;
        CropPlanStatus status;

        if (!catalog.usable() || catalog.speciesById(goal.target()).isEmpty()) {
            missing.add("catalog-unavailable:" + goal.target().canonical());
            diagnostics.add(CropPlanDiagnostic.route("catalog:" + goal.target().canonical()));
            status = CropPlanStatus.BLOCKED;
        } else if (goalMet(state, goal)) {
            status = CropPlanStatus.READY;
            diagnostics.add(CropPlanDiagnostic.already("goal-met"));
        } else {
            List<MutationRule> route = List.of();
            boolean needsMutation = (goal.mode() == CropPlanMode.ACQUIRE_NEW
                    || goal.mode() == CropPlanMode.CROSS_AND_RAISE) && !availableSpecies(state, goal.target());
            if (needsMutation) {
                route = mutationRoute(catalog, state, goal.target());
                if (route == null) {
                    missing.add("mutation-route:" + goal.target().canonical());
                    diagnostics.add(CropPlanDiagnostic.route(goal.target().canonical()));
                    status = CropPlanStatus.BLOCKED;
                    return finish(goal, status, rounds, missing, uncertainties, diagnostics, policy, 0, 0, 0, false);
                }
            } else if ((goal.mode() == CropPlanMode.RAISE_ONLY || goal.mode() == CropPlanMode.BATCH)
                    && !availableSpecies(state, goal.target())) {
                missing.add("parent:" + goal.target().canonical());
                diagnostics.add(CropPlanDiagnostic.parent(goal.target().canonical()));
                return finish(goal, CropPlanStatus.BLOCKED, rounds, missing, uncertainties, diagnostics, policy,
                        0, 0, 0, false);
            }
            if (selection.isEmpty()) {
                missing.addAll(selection.missing().isEmpty() ? List.of("field:none") : selection.missing());
                status = CropPlanStatus.BLOCKED;
            } else if (policy.maxRounds() == 0 || policy.maxNodes() == 0) {
                missing.add(policy.maxRounds() == 0 ? "budget:max-rounds" : "budget:max-nodes");
                diagnostics.add(CropPlanDiagnostic.budget(missing.get(missing.size() - 1)));
                status = CropPlanStatus.STOP;
            } else {
                Deque<MutationRule> pending = new ArrayDeque<>(route);
                while (!goalMet(state, goal) && usedNodes < policy.maxNodes() && usedRounds < policy.maxRounds()) {
                    Planned action = chooseAction(state, goal, policy, pending);
                    if (action == null) {
                        break;
                    }
                    CropField field = selection.usable().get(usedNodes % selection.usable().size());
                    int round = usedNodes + 1;
                    rounds.add(new BreedingRound(round, field.fieldId(), action.action, action.refs(),
                            action.target, 1, action.expectation, action.waitFor, action.uncertainties));
                    uncertainties.addAll(action.uncertainties);
                    apply(state, action);
                    usedNodes++;
                    usedRounds = round;
                    usedFields = Math.min(selection.usable().size(), usedNodes);
                }
                if (goalMet(state, goal)) {
                    status = CropPlanStatus.READY;
                } else if (state.blockedMissing != null) {
                    missing.add(state.blockedMissing);
                    if (state.blockedDiagnostic != null) {
                        diagnostics.add(state.blockedDiagnostic);
                    }
                    status = CropPlanStatus.BLOCKED;
                } else if (usedNodes >= policy.maxNodes() || usedRounds >= policy.maxRounds()) {
                    String reason = usedNodes >= policy.maxNodes() ? "budget:max-nodes" : "budget:max-rounds";
                    missing.add(reason);
                    diagnostics.add(CropPlanDiagnostic.budget(reason));
                    exhausted = true;
                    status = CropPlanStatus.UNCERTAIN;
                } else {
                    missing.add("parent:" + goal.target().canonical());
                    diagnostics.add(CropPlanDiagnostic.parent(goal.target().canonical()));
                    status = CropPlanStatus.BLOCKED;
                }
            }
        }
        return finish(goal, status, rounds, missing, uncertainties, diagnostics, policy, usedRounds, usedNodes,
                usedFields, exhausted);
    }

    private static BreedingPlan finish(CropGoal goal, CropPlanStatus status, List<BreedingRound> rounds,
            List<String> missing, Set<CropUncertainty> uncertainties, List<CropPlanDiagnostic> diagnostics,
            CropPolicy policy, int usedRounds, int usedNodes, int usedFields, boolean exhausted) {
        List<CropPlanStep> steps = new ArrayList<>();
        int order = 0;
        for (BreedingRound round : rounds) {
            order++;
            steps.add(new CropPlanStep(order, round.round(), round.action(), round.fieldId(),
                    round.action() + " " + round.target().canonical() + " parents=" + round.parents().size()
                            + " planned=" + round.plannedOffspring() + " wait=" + round.waitFor()));
        }
        List<String> stableMissing = List.copyOf(new LinkedHashSet<>(missing));
        List<CropPlanDiagnostic> stableDiagnostics = List.copyOf(new LinkedHashSet<>(diagnostics));
        return new BreedingPlan(goal, status, rounds, steps, stableMissing, uncertainties, stableDiagnostics,
                new CropPlanBudget(policy.maxRounds(), policy.maxNodes(), policy.maxFields(), usedRounds, usedNodes,
                        usedFields, exhausted));
    }

    private static boolean goalMet(State state, CropGoal goal) {
        if (goal.mode() == CropPlanMode.BATCH) {
            return totalTarget(state, goal.target()) >= goal.count();
        }
        return qualifiedCount(state, goal.target(), goal.stats()) >= goal.count();
    }

    private static boolean availableSpecies(State state, CropSpeciesId species) {
        for (SeedLot lot : state.seeds) {
            if (lot.species.equals(species) && lot.count > 0) return true;
        }
        for (Unit unit : state.adults) {
            if (unit.species.equals(species)) return true;
        }
        return false;
    }

    private static int totalTarget(State state, CropSpeciesId target) {
        int total = 0;
        for (SeedLot lot : state.seeds) if (lot.species.equals(target)) total += lot.count;
        for (Unit unit : state.adults) if (unit.species.equals(target)) total++;
        return total;
    }

    private static int qualifiedCount(State state, CropSpeciesId target, CropStats threshold) {
        int total = 0;
        for (SeedLot lot : state.seeds) {
            if (lot.species.equals(target) && lot.stats.meets(threshold)) total += lot.count;
        }
        for (Unit unit : state.adults) {
            if (unit.species.equals(target) && unit.stats.meets(threshold)) total++;
        }
        return total;
    }

    private static Planned chooseAction(State state, CropGoal goal, CropPolicy policy,
            Deque<MutationRule> pending) {
        state.blockedMissing = null;
        state.blockedDiagnostic = null;
        if (!pending.isEmpty()) {
            MutationRule rule = pending.peek();
            CropSpeciesId first = rule.parents().first();
            CropSpeciesId second = rule.parents().second();
            if (first.equals(second)) {
                Planned action = ensureSpecies(state, first, rule.minParentStats(), 2, policy);
                if (action != null) return action;
                if (state.blockedMissing != null) return null;
                List<Unit> pair = bestAdults(state, first, rule.minParentStats(), 2);
                if (pair.size() < 2) {
                    block(state, "parent:" + first.canonical(), CropPlanDiagnostic.parent(first.canonical()));
                    return null;
                }
                pending.remove();
                return crossMutation(rule, pair);
            }
            Planned firstAction = ensureSpecies(state, first, rule.minParentStats(), 1, policy);
            if (firstAction != null) return firstAction;
            if (state.blockedMissing != null) return null;
            Planned secondAction = ensureSpecies(state, second, rule.minParentStats(), 1, policy);
            if (secondAction != null) return secondAction;
            if (state.blockedMissing != null) return null;
            List<Unit> firstUnits = bestAdults(state, first, rule.minParentStats(), 1);
            List<Unit> secondUnits = bestAdults(state, second, rule.minParentStats(), 1);
            if (firstUnits.isEmpty() || secondUnits.isEmpty()) {
                block(state, "parent:" + rule.parents().canonical(),
                        CropPlanDiagnostic.parent(rule.parents().canonical()));
                return null;
            }
            pending.remove();
            return crossMutation(rule, List.of(firstUnits.get(0), secondUnits.get(0)));
        }
        Planned ready = ensureSpecies(state, goal.target(), goal.stats(), 2, policy);
        if (ready != null) return ready;
        if (state.blockedMissing != null) return null;
        List<Unit> pair = bestAdults(state, goal.target(), goal.stats(), 2);
        if (pair.size() < 2) {
            block(state, "parent:" + goal.target().canonical(),
                    CropPlanDiagnostic.parent(goal.target().canonical()));
            return null;
        }
        if (goal.mode() == CropPlanMode.BATCH) {
            CropStats plannedStats = goal.stats().isZero() ? pair.get(0).stats : goal.stats();
            return new Planned(CropPlanAction.BATCH_REPRODUCE, pair, null, goal.target(), plannedStats,
                    "planned offspring count intent only; RNG outcome subject to randomness", "outcome",
                    EnumSet.of(CropUncertainty.DROP_UNCERTAIN, CropUncertainty.PARENT_LOSS_RISK));
        }
        CropStats plannedStats = goal.stats().isZero() ? pair.get(0).stats : goal.stats();
        return new Planned(CropPlanAction.RAISE, pair, null, goal.target(), plannedStats,
                "attribute target intent only; RNG outcome subject to randomness", "outcome",
                EnumSet.of(CropUncertainty.STAT_UNCERTAIN, CropUncertainty.PARENT_LOSS_RISK));
    }

    /** Ensures distinct adult units of species meeting required parent stats; plans expansion/raise. */
    private static Planned ensureSpecies(State state, CropSpeciesId species, CropStats required, int needed,
            CropPolicy policy) {
        int qualified = 0;
        int total = 0;
        for (Unit unit : state.adults) {
            if (unit.species.equals(species)) {
                total++;
                if (unit.stats.meets(required)) qualified++;
            }
        }
        if (qualified >= needed) return null;
        int minimumUnits = Math.max(2, needed);
        if (total < minimumUnits) {
            if (!policy.allowExpansion()) {
                block(state, "expansion:" + species.canonical(),
                        CropPlanDiagnostic.parent("expansion:" + species.canonical()));
                return null;
            }
            SeedLot seed = pickSeed(state, species, required);
            if (seed == null) seed = pickSeed(state, species, CropStats.ZERO);
            if (seed != null) {
                boolean lastSeed = totalSeedCount(state, species) <= 1;
                if (!(policy.keepLastParents() && lastSeed && total > 0)) {
                    if (policy.keepLastParents() && lastSeed && total == 0) {
                        block(state, "parent-retention:" + species.canonical(),
                                CropPlanDiagnostic.parent("parent-retention:" + species.canonical()));
                        return null;
                    }
                    return new Planned(CropPlanAction.EXPAND_SEED, List.of(), seed, species, seed.stats,
                            "speculative growth phase; outcome subject to randomness", "growth",
                            EnumSet.of(CropUncertainty.DROP_UNCERTAIN, CropUncertainty.PARENT_LOSS_RISK));
                }
            }
            if (total > 0) {
                Unit source = bestAdults(state, species, CropStats.ZERO, 1).get(0);
                return new Planned(CropPlanAction.EXPAND_PARENT, List.of(source), null, species, source.stats,
                        "speculative increase phase; outcome subject to randomness", "growth",
                        EnumSet.of(CropUncertainty.DROP_UNCERTAIN, CropUncertainty.PARENT_LOSS_RISK));
            }
            block(state, "parent:" + species.canonical(), CropPlanDiagnostic.parent(species.canonical()));
            return null;
        }
        List<Unit> pair = bestAdults(state, species, CropStats.ZERO, 2);
        if (pair.size() < 2) {
            block(state, "parent:" + species.canonical(), CropPlanDiagnostic.parent(species.canonical()));
            return null;
        }
        return new Planned(CropPlanAction.RAISE, pair, null, species, required,
                "attribute target intent only; RNG outcome subject to randomness", "outcome",
                EnumSet.of(CropUncertainty.STAT_UNCERTAIN, CropUncertainty.PARENT_LOSS_RISK));
    }

    private static Planned crossMutation(MutationRule rule, List<Unit> parents) {
        return new Planned(CropPlanAction.CROSS_MUTATION, parents, null, rule.child(), CropStats.ZERO,
                "mutation candidate intent only; RNG outcome subject to randomness", "outcome",
                EnumSet.of(CropUncertainty.MUTATION_UNCERTAIN, CropUncertainty.STAT_UNCERTAIN,
                        CropUncertainty.PARENT_LOSS_RISK));
    }

    private static SeedLot pickSeed(State state, CropSpeciesId species, CropStats minimum) {
        SeedLot best = null;
        for (SeedLot lot : state.seeds) {
            if (lot.count <= 0 || !lot.species.equals(species) || !lot.stats.meets(minimum)) continue;
            if (best == null || compareStats(lot.stats, best.stats) < 0) best = lot;
        }
        return best;
    }

    private static int totalSeedCount(State state, CropSpeciesId species) {
        int total = 0;
        for (SeedLot lot : state.seeds) if (lot.species.equals(species)) total += lot.count;
        return total;
    }

    private static List<Unit> bestAdults(State state, CropSpeciesId species, CropStats minimum, int limit) {
        List<Unit> choices = new ArrayList<>();
        for (Unit unit : state.adults) {
            if (unit.species.equals(species) && unit.stats.meets(minimum)) choices.add(unit);
        }
        choices.sort((a, b) -> {
            int byStats = compareStats(a.stats, b.stats);
            return byStats != 0 ? byStats : Integer.compare(a.id, b.id);
        });
        return choices.subList(0, Math.min(limit, choices.size()));
    }

    private static int compareStats(CropStats a, CropStats b) {
        int c = Integer.compare(b.growth(), a.growth());
        if (c != 0) return c;
        c = Integer.compare(b.gain(), a.gain());
        if (c != 0) return c;
        return Integer.compare(b.resistance(), a.resistance());
    }

    private static void block(State state, String missing, CropPlanDiagnostic diagnostic) {
        state.blockedMissing = missing;
        state.blockedDiagnostic = diagnostic;
    }

    private static void apply(State state, Planned action) {
        if (action.seedLot != null) {
            action.seedLot.count--;
            if (action.seedLot.count <= 0) state.seeds.remove(action.seedLot);
        }
        state.adults.add(new Unit(state.nextId++, action.target, action.plannedStats));
    }

    /** BFS over catalog mutation rules; returns ordered rules needed for one deterministic route. */
    private static List<MutationRule> mutationRoute(CropCatalog catalog, State state, CropSpeciesId target) {
        List<CropSpecies> species = new ArrayList<>(catalog.species());
        species.sort(Comparator.comparing(CropSpecies::id));
        Map<String, MutationRule> allRules = new LinkedHashMap<>();
        for (int i = 0; i < species.size(); i++) {
            for (int j = i; j < species.size(); j++) {
                for (MutationRule rule : catalog.mutationsFor(species.get(i).id(), species.get(j).id())) {
                    allRules.putIfAbsent(rule.ruleId(), rule);
                }
            }
        }
        Set<CropSpeciesId> initial = new TreeSet<>();
        for (SeedLot lot : state.seeds) if (lot.count > 0) initial.add(lot.species);
        for (Unit unit : state.adults) initial.add(unit.species);
        if (initial.contains(target)) return List.of();
        Set<CropSpeciesId> reached = new TreeSet<>(initial);
        Map<CropSpeciesId, MutationRule> parentRule = new LinkedHashMap<>();
        boolean progress = true;
        while (progress && !reached.contains(target)) {
            progress = false;
            List<MutationRule> candidates = new ArrayList<>();
            for (MutationRule rule : allRules.values()) {
                if (reached.contains(rule.parents().first()) && reached.contains(rule.parents().second())
                        && !reached.contains(rule.child())) {
                    candidates.add(rule);
                }
            }
            candidates.sort(Comparator.comparing((MutationRule rule) -> rule.child())
                    .thenComparing(MutationRule::ruleId));
            for (MutationRule rule : candidates) {
                if (!reached.contains(rule.child())) {
                    reached.add(rule.child());
                    parentRule.put(rule.child(), rule);
                    progress = true;
                }
            }
        }
        if (!reached.contains(target)) return null;
        LinkedHashSet<MutationRule> ordered = new LinkedHashSet<>();
        collectRoute(target, initial, parentRule, ordered, new LinkedHashSet<>());
        return List.copyOf(ordered);
    }

    private static void collectRoute(CropSpeciesId species, Set<CropSpeciesId> initial,
            Map<CropSpeciesId, MutationRule> parentRule, LinkedHashSet<MutationRule> ordered,
            Set<CropSpeciesId> visiting) {
        if (initial.contains(species) || !visiting.add(species)) return;
        MutationRule rule = parentRule.get(species);
        if (rule == null) return;
        collectRoute(rule.parents().first(), initial, parentRule, ordered, visiting);
        collectRoute(rule.parents().second(), initial, parentRule, ordered, visiting);
        ordered.add(rule);
    }

    private static final class Unit {
        final int id;
        final CropSpeciesId species;
        final CropStats stats;

        Unit(int id, CropSpeciesId species, CropStats stats) {
            this.id = id;
            this.species = species;
            this.stats = stats;
        }
    }

    private static final class SeedLot {
        final CropSpeciesId species;
        final CropStats stats;
        int count;

        SeedLot(CropSpeciesId species, CropStats stats, int count) {
            this.species = species;
            this.stats = stats;
            this.count = count;
        }
    }

    private static final class Planned {
        final CropPlanAction action;
        final List<Unit> parentUnits;
        final SeedLot seedLot;
        final CropSpeciesId target;
        final CropStats plannedStats;
        final String expectation;
        final String waitFor;
        final Set<CropUncertainty> uncertainties;

        Planned(CropPlanAction action, List<Unit> parentUnits, SeedLot seedLot, CropSpeciesId target,
                CropStats plannedStats, String expectation, String waitFor, Set<CropUncertainty> uncertainties) {
            this.action = action;
            this.parentUnits = List.copyOf(parentUnits);
            this.seedLot = seedLot;
            this.target = target;
            this.plannedStats = plannedStats;
            this.expectation = expectation;
            this.waitFor = waitFor;
            this.uncertainties = Set.copyOf(uncertainties);
        }

        List<CropPlantRef> refs() {
            if (seedLot != null) {
                return List.of(new CropPlantRef(seedLot.species, seedLot.stats));
            }
            List<CropPlantRef> result = new ArrayList<>();
            for (Unit unit : parentUnits) result.add(new CropPlantRef(unit.species, unit.stats));
            return List.copyOf(result);
        }
    }

    private static final class State {
        final List<SeedLot> seeds = new ArrayList<>();
        final List<Unit> adults = new ArrayList<>();
        int nextId;
        String blockedMissing;
        CropPlanDiagnostic blockedDiagnostic;

        static State from(CropStock stock) {
            State state = new State();
            for (CropStock.Seed seed : stock.seeds()) {
                state.seeds.add(new SeedLot(seed.species(), seed.stats(), seed.count()));
            }
            long adultUnits = 0;
            for (CropStock.Parent parent : stock.parents()) adultUnits += parent.count();
            for (CropStock.Plant plant : stock.plants()) adultUnits += plant.count();
            if (adultUnits > 10_000) {
                throw new IllegalArgumentException("parent+plant unit count exceeds planning bound");
            }
            for (CropStock.Parent parent : stock.parents()) {
                for (int i = 0; i < parent.count(); i++) {
                    state.adults.add(new Unit(state.nextId++, parent.species(), parent.stats()));
                }
            }
            for (CropStock.Plant plant : stock.plants()) {
                for (int i = 0; i < plant.count(); i++) {
                    state.adults.add(new Unit(state.nextId++, plant.species(), plant.stats()));
                }
            }
            return state;
        }
    }
}
