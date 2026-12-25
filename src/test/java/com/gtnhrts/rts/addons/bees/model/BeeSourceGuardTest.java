package com.gtnhrts.rts.addons.bees.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.bees.model.BeeSourceGuard.Decision;
import com.gtnhrts.rts.addons.bees.model.BeeSourceGuard.GuardResult;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P125 last-source protection: strict minima, target protection and confirmation boundaries. */
final class BeeSourceGuardTest {

    private static final BeeSpeciesId A = BeeSpeciesId.of("forestry", "speciesA");
    private static final BeeSpeciesId B = BeeSpeciesId.of("forestry", "speciesB");
    private static final BeeSpeciesId C = BeeSpeciesId.of("forestry", "speciesC");
    private static final BeeSpeciesId D = BeeSpeciesId.of("forestry", "speciesD");
    private static final BeeSpeciesId E = BeeSpeciesId.of("forestry", "speciesE");

    private static BeeUnit unit(BeeSpeciesId species, BeeUnitKind kind, Confidence confidence) {
        return new BeeUnit(ItemKey.of("test:bee", 0, species.canonical() + "/" + kind + "/" + confidence),
                species, kind, BeeGenome.empty(),
                BeeEvidence.observed("test", "v1", 1L, confidence, ""));
    }

    private static BeeStock stock(BeeUnit... units) {
        return BeeStock.of(List.of(units), List.of());
    }

    private static BeeUnit[] repeated(BeeSpeciesId species, BeeUnitKind kind, int count, Confidence confidence) {
        BeeUnit[] units = new BeeUnit[count];
        for (int i = 0; i < count; i++) {
            units[i] = unit(species, kind, confidence);
        }
        return units;
    }

    private static BeeUnit[] concat(BeeUnit[]... groups) {
        int size = 0;
        for (BeeUnit[] group : groups) {
            size += group.length;
        }
        BeeUnit[] all = new BeeUnit[size];
        int at = 0;
        for (BeeUnit[] group : groups) {
            System.arraycopy(group, 0, all, at, group.length);
            at += group.length;
        }
        return all;
    }

    private static BeeMutationRule rule(BeeSpeciesId parentA, BeeSpeciesId parentB, BeeSpeciesId child) {
        return new BeeMutationRule(parentA, parentB, child, List.of(), null, "test", "v1");
    }

    private static BeeRoute route(BeeSpeciesId target, BeeMutationRule... rules) {
        List<BeeRouteStep> steps = new java.util.ArrayList<>();
        for (BeeMutationRule rule : rules) {
            steps.add(BeeRouteStep.fromRule(rule));
        }
        return BeeRoute.found(target, steps, List.of(), Map.of("test", "v1"), "version-1", false, List.of());
    }

    private static boolean hasReason(GuardResult result, String fragment) {
        return result.reasons().stream().anyMatch(reason -> reason.contains(fragment));
    }

    @Test
    void cleanSingleStepPlanIsAllowedAndDoesNotMutateStock() {
        BeeStock stock = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 2, Confidence.OBSERVED),
                repeated(B, BeeUnitKind.DRONE, 2, Confidence.OBSERVED)));
        GuardResult result = BeeSourceGuard.check(route(C, rule(A, B, C)), stock, BeeSourcePolicy.strict());
        assertEquals(Decision.ALLOW, result.decision());
        assertTrue(result.executable());
        assertFalse(result.requiresExplicitConfirmation());
        assertTrue(result.reasons().contains("noProtectedSourceExhausted"));
        assertTrue(result.protectedSpecies().isEmpty());
        // The guard is read-only: stock counts are unchanged after the check.
        assertEquals(2L, stock.count(A, BeeUnitKind.PRINCESS));
        assertEquals(2L, stock.count(B, BeeUnitKind.DRONE));
    }

    @Test
    void consumingTheLastPrincessOrDroneBlocksWith107ByDefault() {
        BeeStock lastPrincess = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 1, Confidence.OBSERVED),
                repeated(B, BeeUnitKind.DRONE, 2, Confidence.OBSERVED)));
        GuardResult princessResult = BeeSourceGuard.check(route(C, rule(A, B, C)), lastPrincess,
                BeeSourcePolicy.strict());
        assertEquals(Decision.BLOCK, princessResult.decision());
        assertFalse(princessResult.executable());
        assertTrue(hasReason(princessResult, "RTS-BEES-107:keepLastPrincess:" + A.canonical()));
        assertTrue(hasReason(princessResult, "RTS-BEES-107:lastOfSpecies:" + A.canonical()));
        assertTrue(hasReason(princessResult, "confirmationNotProvided"));
        assertEquals(List.of(A.canonical()), princessResult.protectedSpecies());

        BeeStock lastDrone = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 2, Confidence.OBSERVED),
                repeated(B, BeeUnitKind.DRONE, 1, Confidence.OBSERVED)));
        GuardResult droneResult = BeeSourceGuard.check(route(C, rule(A, B, C)), lastDrone, BeeSourcePolicy.strict());
        assertEquals(Decision.BLOCK, droneResult.decision());
        assertTrue(hasReason(droneResult, "RTS-BEES-107:keepLastDrone:" + B.canonical()));
        assertTrue(hasReason(droneResult, "RTS-BEES-107:lastOfSpecies:" + B.canonical()));
        assertEquals(List.of(B.canonical()), droneResult.protectedSpecies());
    }

    @Test
    void explicitConfirmationTurnsALastSourceConflictIntoConfirmButNeverWhenFutureReliance() {
        BeeStock lastPrincess = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 1, Confidence.OBSERVED),
                repeated(B, BeeUnitKind.DRONE, 2, Confidence.OBSERVED)));
        GuardResult confirmed = BeeSourceGuard.check(route(C, rule(A, B, C)), lastPrincess,
                BeeSourcePolicy.strict(), true);
        assertEquals(Decision.CONFIRM, confirmed.decision());
        assertTrue(confirmed.executable());
        assertTrue(confirmed.requiresExplicitConfirmation());
        assertTrue(hasReason(confirmed, "RTS-BEES-107:keepLastPrincess:" + A.canonical()));
        assertTrue(confirmed.reasons().contains("confirmedByPlayer"));
        assertFalse(hasReason(confirmed, "futureReliance"));

        // Two-step route: step 2 uses a planned-but-unobserved C princess and consumes D's last drone.
        BeeStock lastDroneWithFuture = stock(concat(
                repeated(A, BeeUnitKind.PRINCESS, 2, Confidence.OBSERVED),
                repeated(B, BeeUnitKind.DRONE, 2, Confidence.OBSERVED),
                repeated(D, BeeUnitKind.DRONE, 1, Confidence.OBSERVED)));
        BeeRoute twoStep = route(E, rule(A, B, C), rule(C, D, E));
        GuardResult blocked = BeeSourceGuard.check(twoStep, lastDroneWithFuture, BeeSourcePolicy.strict());
        assertEquals(Decision.BLOCK, blocked.decision());
        assertTrue(hasReason(blocked, "RTS-BEES-107:keepLastDrone:" + D.canonical()));
        assertTrue(hasReason(blocked, "futureReliance:plannedOffspring"));
        GuardResult cannotConfirm = BeeSourceGuard.check(twoStep, lastDroneWithFuture, BeeSourcePolicy.strict(), true);
        assertEquals(Decision.BLOCK, cannotConfirm.decision());
        assertTrue(hasReason(cannotConfirm, "cannotConfirmFutureReliance"));
        assertFalse(cannotConfirm.reasons().contains("confirmedByPlayer"));
    }

    @Test
    void protectLastOfSpeciesAndTargetProtectionAreIndependentOfPerKindMinima() {
        BeeStock twoUnits = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 1, Confidence.OBSERVED),
                repeated(B, BeeUnitKind.DRONE, 1, Confidence.OBSERVED)));
        BeeSourcePolicy speciesOnly = new BeeSourcePolicy(0, 0, 0, true);
        GuardResult speciesBlocked = BeeSourceGuard.check(route(C, rule(A, B, C)), twoUnits, speciesOnly);
        assertEquals(Decision.BLOCK, speciesBlocked.decision());
        assertTrue(hasReason(speciesBlocked, "lastOfSpecies:" + A.canonical()));
        assertTrue(hasReason(speciesBlocked, "lastOfSpecies:" + B.canonical()));
        assertFalse(hasReason(speciesBlocked, "keepLastPrincess"));
        assertEquals(List.of(A.canonical(), B.canonical()), speciesBlocked.protectedSpecies());

        GuardResult permissive = BeeSourceGuard.check(route(C, rule(A, B, C)), twoUnits, BeeSourcePolicy.none());
        assertEquals(Decision.ALLOW, permissive.decision());
        assertTrue(permissive.protectedSpecies().isEmpty());

        // A queen of the same species keeps the species alive even when its last princess is used.
        BeeUnit[] withQueen = concat(repeated(A, BeeUnitKind.PRINCESS, 1, Confidence.OBSERVED),
                repeated(A, BeeUnitKind.QUEEN, 1, Confidence.OBSERVED),
                repeated(B, BeeUnitKind.DRONE, 2, Confidence.OBSERVED));
        GuardResult queenKeepsSpecies = BeeSourceGuard.check(route(C, rule(A, B, C)), stock(withQueen), speciesOnly);
        assertEquals(Decision.ALLOW, queenKeepsSpecies.decision());

        // Target species is protected even when every policy option is disabled.
        BeeStock targetStock = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 1, Confidence.OBSERVED),
                repeated(B, BeeUnitKind.DRONE, 2, Confidence.OBSERVED)));
        GuardResult targetBlocked = BeeSourceGuard.check(route(A, rule(A, B, A)), targetStock,
                BeeSourcePolicy.none());
        assertEquals(Decision.BLOCK, targetBlocked.decision());
        assertTrue(hasReason(targetBlocked, "RTS-BEES-107:lastOfTargetSpecies:" + A.canonical()));
        assertEquals(List.of(A.canonical()), targetBlocked.protectedSpecies());
    }

    @Test
    void nonActionableUnitsNeverCountAsProtectedSupply() {
        BeeUnit[] units = concat(repeated(A, BeeUnitKind.PRINCESS, 1, Confidence.CONFIRMED),
                repeated(A, BeeUnitKind.PRINCESS, 3, Confidence.ESTIMATED),
                repeated(B, BeeUnitKind.DRONE, 2, Confidence.OBSERVED),
                repeated(B, BeeUnitKind.DRONE, 3, Confidence.UNKNOWN));
        BeeStock stock = stock(units);
        assertEquals(1L, stock.count(A, BeeUnitKind.PRINCESS));
        GuardResult result = BeeSourceGuard.check(route(C, rule(A, B, C)), stock, BeeSourcePolicy.strict());
        assertEquals(Decision.BLOCK, result.decision());
        assertTrue(hasReason(result, "keepLastPrincess:" + A.canonical()));
        // With only estimated/unknown bees nothing is available at all.
        BeeStock onlyUncertain = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 3, Confidence.ESTIMATED),
                repeated(B, BeeUnitKind.DRONE, 3, Confidence.UNKNOWN)));
        GuardResult insufficient = BeeSourceGuard.check(route(C, rule(A, B, C)), onlyUncertain,
                BeeSourcePolicy.none());
        assertEquals(Decision.BLOCK, insufficient.decision());
        assertTrue(hasReason(insufficient, "RTS-BEES-106:insufficientStock"));
        assertFalse(hasReason(insufficient, "RTS-BEES-107"));
    }

    @Test
    void missingParentsAlreadySatisfiedAndNotFoundRoutesHaveExplicitDecisions() {
        BeeStock noDrone = stock(repeated(A, BeeUnitKind.PRINCESS, 4, Confidence.OBSERVED));
        GuardResult missing = BeeSourceGuard.check(route(C, rule(A, B, C)), noDrone, BeeSourcePolicy.strict());
        assertEquals(Decision.BLOCK, missing.decision());
        assertTrue(hasReason(missing, "RTS-BEES-106:insufficientStock:"));
        assertTrue(missing.protectedSpecies().isEmpty());
        assertFalse(hasReason(missing, "RTS-BEES-107"));

        BeeStock rich = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 3, Confidence.OBSERVED),
                repeated(B, BeeUnitKind.DRONE, 3, Confidence.OBSERVED)));
        BeeRoute alreadyOwned = BeeRoute.found(C, List.of(), List.of(), Map.of("test", "v1"), "version-1", true,
                List.of());
        GuardResult owned = BeeSourceGuard.check(alreadyOwned, rich, BeeSourcePolicy.strict());
        assertEquals(Decision.ALLOW, owned.decision());
        assertEquals(List.of("noConsumption"), owned.reasons());

        BeeRoute notFound = BeeRoute.notFound(C, List.of("missingRule:" + C.canonical()), List.of(),
                Map.of("test", "v1"), "version-1", List.of());
        GuardResult absent = BeeSourceGuard.check(notFound, rich, BeeSourcePolicy.strict(), true);
        assertEquals(Decision.BLOCK, absent.decision());
        assertTrue(hasReason(absent, "RTS-BEES-106:noRoute"));
    }

    @Test
    void futureRelianceAloneIsReportedAsInformationAndPolicyIsValidated() {
        BeeStock stock = stock(concat(
                repeated(A, BeeUnitKind.PRINCESS, 2, Confidence.OBSERVED),
                repeated(B, BeeUnitKind.DRONE, 2, Confidence.OBSERVED),
                repeated(D, BeeUnitKind.DRONE, 1, Confidence.OBSERVED)));
        BeeRoute twoStep = route(E, rule(A, B, C), rule(C, D, E));
        GuardResult allow = BeeSourceGuard.check(twoStep, stock, BeeSourcePolicy.none());
        assertEquals(Decision.ALLOW, allow.decision());
        assertTrue(allow.reasons().contains("futureReliance:plannedOffspring"));
        assertTrue(allow.protectedSpecies().isEmpty());
        // Explicit confirmation does not turn a non-protected plan into CONFIRM.
        GuardResult stillAllow = BeeSourceGuard.check(twoStep, stock, BeeSourcePolicy.none(), true);
        assertEquals(Decision.ALLOW, stillAllow.decision());

        assertEquals(1, BeeSourcePolicy.strict().minimumFor(BeeUnitKind.PRINCESS));
        assertEquals(1, BeeSourcePolicy.strict().minimumFor(BeeUnitKind.DRONE));
        assertEquals(1, BeeSourcePolicy.strict().minimumFor(BeeUnitKind.QUEEN));
        assertTrue(BeeSourcePolicy.strict().protectLastOfSpecies());
        assertEquals(0, BeeSourcePolicy.none().minimumFor(BeeUnitKind.QUEEN));
        assertThrows(IllegalArgumentException.class, () -> new BeeSourcePolicy(-1, 0, 0, true));
        assertThrows(IllegalArgumentException.class, () -> new BeeSourcePolicy(0, -1, 0, true));
        assertThrows(IllegalArgumentException.class, () -> new BeeSourcePolicy(0, 0, 1_000_001, true));
        assertThrows(NullPointerException.class, () -> BeeSourceGuard.check(null, stock, BeeSourcePolicy.strict()));
        assertThrows(NullPointerException.class, () -> BeeSourceGuard.check(twoStep, null, BeeSourcePolicy.strict()));
        assertThrows(NullPointerException.class, () -> BeeSourceGuard.check(twoStep, stock, null));
    }
}
