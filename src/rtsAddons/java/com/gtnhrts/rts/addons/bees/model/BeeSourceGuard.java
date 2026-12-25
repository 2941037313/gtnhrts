package com.gtnhrts.rts.addons.bees.model;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Read-only last-source guard.
 *
 * <p>All decisions are derived from actionable stock only (CONFIRMED/OBSERVED evidence). A planned
 * consumption that would leave fewer than the policy minimum of a kind, or zero units of a species
 * protected by {@code protectLastOfSpecies} or the route's target species, is a hard protection
 * violation (RTS-BEES-107). Without explicit player confirmation it is {@link Decision#BLOCK}.
 * With explicit confirmation it becomes {@link Decision#CONFIRM} only when the plan does not rely
 * on planned-but-unobserved offspring to obtain parents; relying on future offspring can never be
 * confirmed. Nothing is consumed or modified by this class.</p>
 */
public final class BeeSourceGuard {

    public enum Decision {
        ALLOW,
        CONFIRM,
        BLOCK
    }

    public record GuardResult(Decision decision, List<String> reasons, List<String> protectedSpecies) {

        public GuardResult {
            Objects.requireNonNull(decision, "decision");
            reasons = List.copyOf(Objects.requireNonNull(reasons, "reasons"));
            protectedSpecies = List.copyOf(Objects.requireNonNull(protectedSpecies, "protectedSpecies"));
        }

        public boolean executable() {
            return decision != Decision.BLOCK;
        }

        public boolean requiresExplicitConfirmation() {
            return decision == Decision.CONFIRM;
        }
    }

    private BeeSourceGuard() {
    }

    public static GuardResult check(BeeRoute route, BeeStock stock, BeeSourcePolicy policy) {
        return check(route, stock, policy, false);
    }

    /**
     * @param playerConfirmed true only when the caller holds an explicit player confirmation for
     *                        this plan; it never overrides reliance on unoccurred offspring.
     */
    public static GuardResult check(BeeRoute route, BeeStock stock, BeeSourcePolicy policy,
            boolean playerConfirmed) {
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(stock, "stock");
        Objects.requireNonNull(policy, "policy");
        TreeSet<String> reasons = new TreeSet<>();
        if (!route.found()) {
            reasons.add(BeeDiagnostics.NO_ROUTE + ":noRoute");
            return new GuardResult(Decision.BLOCK, List.copyOf(reasons), List.of());
        }
        if (route.steps().isEmpty()) {
            reasons.add("noConsumption");
            return new GuardResult(Decision.ALLOW, List.copyOf(reasons), List.of());
        }

        TreeMap<SlotKey, Integer> initialActual = new TreeMap<>();
        for (BeeUnit unit : stock.actionableUnits()) {
            if (unit.species() != null) {
                initialActual.merge(new SlotKey(unit.species(), unit.kind()), 1, Integer::sum);
            }
        }
        TreeMap<SlotKey, Integer> actual = new TreeMap<>(initialActual);
        TreeMap<SlotKey, Integer> future = new TreeMap<>();
        TreeMap<SlotKey, Integer> usedActual = new TreeMap<>();
        boolean futureReliance = false;
        boolean insufficientsStock = false;

        for (BeeRouteStep step : route.steps()) {
            Orientation orientation = chooseOrientation(step, actual, future);
            if (orientation == null) {
                reasons.add(BeeDiagnostics.NO_ROUTE + ":insufficientStock:" + step.ruleSignature());
                insufficientsStock = true;
                break;
            }
            Consume princess = consume(new SlotKey(orientation.princess, BeeUnitKind.PRINCESS),
                    actual, future, usedActual);
            Consume drone = consume(new SlotKey(orientation.drone, BeeUnitKind.DRONE),
                    actual, future, usedActual);
            if (!princess.fromActual || !drone.fromActual) {
                futureReliance = true;
            }
            // Planned offspring are only a planning placeholder; they are never counted as actual stock.
            future.merge(new SlotKey(step.child(), BeeUnitKind.PRINCESS), 1, Integer::sum);
            future.merge(new SlotKey(step.child(), BeeUnitKind.DRONE), 1, Integer::sum);
        }

        if (insufficientsStock) {
            return new GuardResult(Decision.BLOCK, List.copyOf(reasons), List.of());
        }

        TreeSet<String> violations = new TreeSet<>();
        TreeSet<BeeSpeciesId> protectedSpecies = new TreeSet<>();
        TreeSet<BeeSpeciesId> touchedSpecies = new TreeSet<>();
        for (java.util.Map.Entry<SlotKey, Integer> entry : usedActual.entrySet()) {
            if (entry.getValue() <= 0) {
                continue;
            }
            SlotKey key = entry.getKey();
            touchedSpecies.add(key.species);
            int remaining = initialActual.getOrDefault(key, 0) - entry.getValue();
            int minimum = policy.minimumFor(key.kind);
            if (minimum > 0 && remaining < minimum) {
                violations.add(BeeDiagnostics.LAST_SOURCE_PROTECTED + ":keepLast" + suffix(key.kind)
                        + ":" + key.species.canonical());
                protectedSpecies.add(key.species);
            }
        }
        if (policy.protectLastOfSpecies()) {
            for (BeeSpeciesId species : touchedSpecies) {
                int remainingTotal = 0;
                for (BeeUnitKind kind : BeeUnitKind.values()) {
                    SlotKey key = new SlotKey(species, kind);
                    remainingTotal += initialActual.getOrDefault(key, 0) - usedActual.getOrDefault(key, 0);
                }
                if (remainingTotal <= 0) {
                    violations.add(BeeDiagnostics.LAST_SOURCE_PROTECTED + ":lastOfSpecies:" + species.canonical());
                    protectedSpecies.add(species);
                }
            }
        }
        BeeSpeciesId target = route.target();
        if (touchedSpecies.contains(target)) {
            int remainingTotal = 0;
            for (BeeUnitKind kind : BeeUnitKind.values()) {
                SlotKey key = new SlotKey(target, kind);
                remainingTotal += initialActual.getOrDefault(key, 0) - usedActual.getOrDefault(key, 0);
            }
            if (remainingTotal <= 0) {
                violations.add(BeeDiagnostics.LAST_SOURCE_PROTECTED + ":lastOfTargetSpecies:"
                        + target.canonical());
                protectedSpecies.add(target);
            }
        }

        if (!violations.isEmpty()) {
            reasons.addAll(violations);
            if (futureReliance) {
                reasons.add("futureReliance:plannedOffspring");
            }
            if (playerConfirmed && !futureReliance) {
                reasons.add("confirmedByPlayer");
                return new GuardResult(Decision.CONFIRM, List.copyOf(reasons), speciesTokens(protectedSpecies));
            }
            if (playerConfirmed) {
                reasons.add("cannotConfirmFutureReliance");
            } else {
                reasons.add("confirmationNotProvided");
            }
            return new GuardResult(Decision.BLOCK, List.copyOf(reasons), speciesTokens(protectedSpecies));
        }

        reasons.add("noProtectedSourceExhausted");
        if (futureReliance) {
            reasons.add("futureReliance:plannedOffspring");
        }
        return new GuardResult(Decision.ALLOW, List.copyOf(reasons), List.of());
    }

    private static String suffix(BeeUnitKind kind) {
        return switch (kind) {
            case PRINCESS -> "Princess";
            case DRONE -> "Drone";
            case QUEEN -> "Queen";
        };
    }

    private static List<String> speciesTokens(TreeSet<BeeSpeciesId> species) {
        List<String> tokens = new ArrayList<>();
        for (BeeSpeciesId id : species) {
            tokens.add(id.canonical());
        }
        return List.copyOf(tokens);
    }

    private static Orientation chooseOrientation(BeeRouteStep step, TreeMap<SlotKey, Integer> actual,
            TreeMap<SlotKey, Integer> future) {
        Orientation forward = new Orientation(step.parentA(), step.parentB());
        Orientation reverse = new Orientation(step.parentB(), step.parentA());
        Orientation chosen = null;
        int chosenCost = Integer.MAX_VALUE;
        for (Orientation candidate : List.of(forward, reverse)) {
            SlotKey princessKey = new SlotKey(candidate.princess, BeeUnitKind.PRINCESS);
            SlotKey droneKey = new SlotKey(candidate.drone, BeeUnitKind.DRONE);
            int availablePrincess = actual.getOrDefault(princessKey, 0) + future.getOrDefault(princessKey, 0);
            int availableDrone = actual.getOrDefault(droneKey, 0) + future.getOrDefault(droneKey, 0);
            if (availablePrincess <= 0 || availableDrone <= 0) {
                continue;
            }
            int cost = (actual.getOrDefault(princessKey, 0) > 0 ? 0 : 1)
                    + (actual.getOrDefault(droneKey, 0) > 0 ? 0 : 1);
            if (cost < chosenCost || (cost == chosenCost && chosen != null
                    && orientationKey(candidate).compareTo(orientationKey(chosen)) < 0)) {
                chosen = candidate;
                chosenCost = cost;
            }
        }
        return chosen;
    }

    private static String orientationKey(Orientation orientation) {
        return orientation.princess.canonical() + "|" + orientation.drone.canonical();
    }

    private static Consume consume(SlotKey key, TreeMap<SlotKey, Integer> actual,
            TreeMap<SlotKey, Integer> future, TreeMap<SlotKey, Integer> usedActual) {
        int actualCount = actual.getOrDefault(key, 0);
        if (actualCount > 0) {
            actual.put(key, actualCount - 1);
            usedActual.merge(key, 1, Integer::sum);
            return new Consume(true);
        }
        int futureCount = future.getOrDefault(key, 0);
        if (futureCount > 0) {
            future.put(key, futureCount - 1);
            return new Consume(false);
        }
        return new Consume(false);
    }

    private record Orientation(BeeSpeciesId princess, BeeSpeciesId drone) {
    }

    private record Consume(boolean fromActual) {
    }

    private record SlotKey(BeeSpeciesId species, BeeUnitKind kind) implements Comparable<SlotKey> {
        @Override
        public int compareTo(SlotKey other) {
            int bySpecies = species.canonical().compareTo(other.species.canonical());
            return bySpecies != 0 ? bySpecies : kind.compareTo(other.kind);
        }
    }
}
