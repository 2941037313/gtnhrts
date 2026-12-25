package com.gtnhrts.rts.addons.bees.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import com.gtnhrts.rts.addons.bees.model.BeeMutationRule.Condition;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P125 bounded deterministic route planning, uncertainty reporting and catalog-version binding. */
final class BeeRoutePlannerTest {

    private static final BeeSpeciesId A = BeeSpeciesId.of("forestry", "speciesA");
    private static final BeeSpeciesId B = BeeSpeciesId.of("forestry", "speciesB");
    private static final BeeSpeciesId C = BeeSpeciesId.of("forestry", "speciesC");
    private static final BeeSpeciesId D = BeeSpeciesId.of("forestry", "speciesD");
    private static final BeeSpeciesId E = BeeSpeciesId.of("forestry", "speciesE");
    private static final BeeSpeciesId F = BeeSpeciesId.of("forestry", "speciesF");
    private static final BeeSpeciesId T = BeeSpeciesId.of("forestry", "speciesT");
    private static final BeeSpeciesId X = BeeSpeciesId.of("forestry", "speciesX");

    private static BeeUnit unit(BeeSpeciesId species, BeeUnitKind kind, Confidence confidence) {
        return new BeeUnit(ItemKey.of("test:bee", 0, species.canonical() + "/" + kind + "/" + confidence),
                species, kind, BeeGenome.empty(),
                BeeEvidence.observed("test", "v1", 7L, confidence, ""));
    }

    private static BeeUnit[] repeated(BeeSpeciesId species, BeeUnitKind kind, int count) {
        BeeUnit[] units = new BeeUnit[count];
        for (int i = 0; i < count; i++) {
            units[i] = unit(species, kind, Confidence.OBSERVED);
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

    private static BeeStock stock(BeeUnit... units) {
        return BeeStock.of(List.of(units), List.of());
    }

    private static BeeMutationRule rule(BeeSpeciesId parentA, BeeSpeciesId parentB, BeeSpeciesId child,
            List<Condition> conditions, Double chance) {
        return new BeeMutationRule(parentA, parentB, child, conditions, chance, "test", "v1");
    }

    private static BeeMutationRule rule(BeeSpeciesId parentA, BeeSpeciesId parentB, BeeSpeciesId child) {
        return rule(parentA, parentB, child, List.of(), null);
    }

    private static BeeCatalog catalog(List<BeeSpeciesId> species, List<BeeMutationRule> rules) {
        return new BeeCatalog(species, rules, List.of(), Map.of("test", "v1"));
    }

    private static boolean hasToken(List<String> tokens, String fragment) {
        return tokens.stream().anyMatch(token -> token.contains(fragment));
    }

    @Test
    void alreadyOwnedTargetNeedsNoRuleAndIsBoundToTheCatalogVersion() {
        BeeCatalog catalog = catalog(List.of(A, B), List.of());
        BeeStock owned = stock(unit(A, BeeUnitKind.QUEEN, Confidence.OBSERVED));
        BeeRoute route = BeeRoutePlanner.plan(catalog, owned, A, BeeSourcePolicy.strict());
        assertTrue(route.found());
        assertTrue(route.alreadyInStock());
        assertTrue(route.steps().isEmpty());
        assertTrue(route.missing().isEmpty());
        assertTrue(route.uncertainties().isEmpty());
        assertEquals(catalog.version(), route.catalogVersion());
        assertEquals(catalog.sourceVersions(), route.sourceVersions());
        assertTrue(route.isValidFor(catalog));
        assertTrue(route.isValidFor(catalog.version()));
        assertFalse(route.isValidFor("another-version"));
        assertFalse(route.isValidFor((BeeCatalog) null));
        assertTrue(route.diagnostics().isEmpty());
        assertFalse(route.hasDiagnostic(BeeDiagnostics.NO_ROUTE));

        // Estimated-only target is not owned, and no rule was invented from the item name.
        BeeStock estimated = stock(unit(A, BeeUnitKind.QUEEN, Confidence.ESTIMATED));
        BeeRoute notFound = BeeRoutePlanner.plan(catalog, estimated, A, BeeSourcePolicy.none());
        assertFalse(notFound.found());
        assertFalse(notFound.alreadyInStock());
        assertTrue(notFound.steps().isEmpty());
        assertTrue(notFound.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertTrue(notFound.missing().contains("missingRule:" + A.canonical()));
        assertEquals(catalog.version(), notFound.catalogVersion());
    }

    @Test
    void simpleRouteSupportsEitherParentOrientationAndSelfingOnlyWhenDeclared() {
        BeeCatalog catalog = catalog(List.of(A, B, C), List.of(rule(A, B, C, List.of(), 0.37d)));
        BeeRoute forward = BeeRoutePlanner.plan(catalog, stock(concat(
                repeated(A, BeeUnitKind.PRINCESS, 1), repeated(B, BeeUnitKind.DRONE, 1))), C, BeeSourcePolicy.none());
        assertTrue(forward.found());
        assertFalse(forward.alreadyInStock());
        assertEquals(1, forward.steps().size());
        BeeRouteStep step = forward.steps().get(0);
        assertEquals(A, step.parentA());
        assertEquals(B, step.parentB());
        assertEquals(C, step.child());
        assertFalse(step.uncertain());
        assertEquals("forestry:speciesA+forestry:speciesB->forestry:speciesC", step.ruleSignature());
        assertTrue(step.evidence().detail().contains("chance=0.37"));
        assertFalse(forward.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertFalse(forward.hasDiagnostic(BeeDiagnostics.LAST_SOURCE_PROTECTED));
        assertTrue(forward.uncertainties().isEmpty());

        // Reverse orientation: princess of parentB + drone of parentA.
        BeeRoute reverse = BeeRoutePlanner.plan(catalog, stock(concat(
                repeated(B, BeeUnitKind.PRINCESS, 1), repeated(A, BeeUnitKind.DRONE, 1))), C, BeeSourcePolicy.none());
        assertTrue(reverse.found());
        assertEquals(1, reverse.steps().size());
        assertEquals(A, reverse.steps().get(0).parentA());
        assertEquals(B, reverse.steps().get(0).parentB());

        // A changed source version invalidates the old route and yields a different catalog version.
        BeeCatalog rebuilt = new BeeCatalog(List.of(A, B, C), List.of(rule(A, B, C, List.of(), 0.37d)),
                List.of(), Map.of("test", "v2"));
        assertNotEquals(catalog.version(), rebuilt.version());
        assertFalse(forward.isValidFor(rebuilt));
        BeeRoute newRoute = BeeRoutePlanner.plan(rebuilt, stock(concat(
                repeated(A, BeeUnitKind.PRINCESS, 1), repeated(B, BeeUnitKind.DRONE, 1))), C, BeeSourcePolicy.none());
        assertEquals(rebuilt.version(), newRoute.catalogVersion());
        assertEquals(Map.of("test", "v2"), newRoute.sourceVersions());

        // Explicit selfing rule requires both a princess and a drone of the same species.
        BeeCatalog selfing = catalog(List.of(A, C), List.of(rule(A, A, C)));
        BeeRoute selfed = BeeRoutePlanner.plan(selfing, stock(concat(
                repeated(A, BeeUnitKind.PRINCESS, 1), repeated(A, BeeUnitKind.DRONE, 1))), C, BeeSourcePolicy.none());
        assertTrue(selfed.found());
        assertEquals(1, selfed.steps().size());
        assertEquals(A, selfed.steps().get(0).parentA());
        assertEquals(A, selfed.steps().get(0).parentB());
        BeeRoute noDrone = BeeRoutePlanner.plan(selfing, stock(repeated(A, BeeUnitKind.PRINCESS, 2)), C,
                BeeSourcePolicy.none());
        assertFalse(noDrone.found());
        assertTrue(noDrone.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertTrue(hasToken(noDrone.missing(), "missingDrone:" + A.canonical()));

        // Without a declared selfing rule, same-species parents are not invented into an edge.
        BeeCatalog noSelfRule = catalog(List.of(A, C), List.of());
        BeeRoute noEdge = BeeRoutePlanner.plan(noSelfRule, stock(concat(
                repeated(A, BeeUnitKind.PRINCESS, 1), repeated(A, BeeUnitKind.DRONE, 1))), C, BeeSourcePolicy.none());
        assertFalse(noEdge.found());
        assertTrue(noEdge.missing().contains("missingRule:" + C.canonical()));
    }

    @Test
    void fewestStepsWinAndChainsUseDerivedChildrenAsPlannedFutureParents() {
        BeeMutationRule first = rule(A, B, C);
        BeeMutationRule second = rule(C, D, T);
        BeeMutationRule direct = rule(A, B, T);
        BeeStock stock = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 1), repeated(B, BeeUnitKind.DRONE, 1),
                repeated(D, BeeUnitKind.DRONE, 1)));
        BeeCatalog withDirect = catalog(List.of(A, B, C, D, T), List.of(first, second, direct));
        BeeRoute directRoute = BeeRoutePlanner.plan(withDirect, stock, T, BeeSourcePolicy.none());
        assertTrue(directRoute.found());
        assertEquals(1, directRoute.steps().size());
        assertEquals(T, directRoute.steps().get(0).child());
        assertEquals("forestry:speciesA+forestry:speciesB->forestry:speciesT",
                directRoute.steps().get(0).ruleSignature());

        BeeCatalog chained = catalog(List.of(A, B, C, D, T), List.of(first, second));
        BeeRoute chain = BeeRoutePlanner.plan(chained, stock, T, BeeSourcePolicy.none());
        assertTrue(chain.found());
        assertEquals(2, chain.steps().size());
        assertEquals(C, chain.steps().get(0).child());
        assertEquals(T, chain.steps().get(1).child());
        assertEquals(2, chain.steps().size());
        assertTrue(chain.uncertainties().isEmpty());
        assertFalse(chain.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
    }

    @Test
    void knownConditionsBeatUnknownConditionsAndViolatedRulesAreNeverUsed() {
        BeeMutationRule uncertain = rule(A, B, T, List.of(Condition.observed("day"),
                Condition.unknown("flower:red")), null);
        BeeMutationRule known = rule(C, B, T, List.of(Condition.observed("day")), 0.2d);
        BeeStock stock = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 1), repeated(C, BeeUnitKind.PRINCESS, 1),
                repeated(B, BeeUnitKind.DRONE, 1)));
        BeeCatalog both = catalog(List.of(A, B, C, T), List.of(uncertain, known));
        BeeRoute preferred = BeeRoutePlanner.plan(both, stock, T, BeeSourcePolicy.none());
        assertTrue(preferred.found());
        assertEquals(1, preferred.steps().size());
        assertEquals(C, preferred.steps().get(0).parentA());
        assertFalse(preferred.steps().get(0).uncertain());
        assertFalse(preferred.hasDiagnostic(BeeDiagnostics.RULE_INCOMPLETE));
        assertTrue(preferred.uncertainties().isEmpty());

        BeeCatalog uncertainOnly = catalog(List.of(A, B, C, T), List.of(uncertain));
        BeeRoute reported = BeeRoutePlanner.plan(uncertainOnly, stock, T, BeeSourcePolicy.none());
        assertTrue(reported.found());
        BeeRouteStep step = reported.steps().get(0);
        assertTrue(step.uncertain());
        assertEquals(1L, step.uncertainConditionCount());
        assertEquals(1, step.knownConditionCount());
        assertEquals(List.of("flower:red"), step.uncertainConditionKeys());
        assertTrue(reported.uncertainties().contains("condition:flower:red"));
        assertTrue(reported.hasDiagnostic(BeeDiagnostics.RULE_INCOMPLETE));
        assertFalse(reported.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertTrue(step.evidence().detail().contains("chance=unknown"));

        BeeMutationRule violated = rule(A, B, T, List.of(Condition.violated("rain")), null);
        BeeCatalog violatedOnly = catalog(List.of(A, B, T), List.of(violated));
        BeeStock enough = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 2), repeated(B, BeeUnitKind.DRONE, 2)));
        BeeRoute blocked = BeeRoutePlanner.plan(violatedOnly, enough, T, BeeSourcePolicy.none());
        assertFalse(blocked.found());
        assertTrue(blocked.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertTrue(hasToken(blocked.missing(), "ruleConditionsViolated:" + violated.signature()));
        assertTrue(hasToken(blocked.missing(), "noUsableRule:" + T.canonical()));

        // The violated rule is skipped while a valid alternative still produces T.
        BeeMutationRule alternative = rule(C, B, T, List.of(Condition.observed("day")), null);
        BeeCatalog mixed = catalog(List.of(A, B, C, T), List.of(violated, alternative));
        BeeStock mixedStock = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 1), repeated(C, BeeUnitKind.PRINCESS, 1),
                repeated(B, BeeUnitKind.DRONE, 1)));
        BeeRoute viaAlternative = BeeRoutePlanner.plan(mixed, mixedStock, T, BeeSourcePolicy.none());
        assertTrue(viaAlternative.found());
        assertEquals(C, viaAlternative.steps().get(0).parentA());
        assertFalse(viaAlternative.hasDiagnostic(BeeDiagnostics.RULE_INCOMPLETE));
    }

    @Test
    void missingParentsRulesAndUnknownStockAreExplainedExplicitly() {
        BeeMutationRule targetRule = rule(A, B, T);
        BeeCatalog catalog = catalog(List.of(A, B, T), List.of(targetRule));
        // Only a princess of A exists: no drone of B (and no reverse parents).
        BeeRoute missingDrone = BeeRoutePlanner.plan(catalog, stock(repeated(A, BeeUnitKind.PRINCESS, 1)), T,
                BeeSourcePolicy.none());
        assertFalse(missingDrone.found());
        assertTrue(missingDrone.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertTrue(missingDrone.missing().contains("missingDrone:" + B.canonical()));
        assertTrue(missingDrone.missing().contains("missingPrincess:" + B.canonical()));
        assertTrue(missingDrone.missing().contains("missingDrone:" + A.canonical()));

        // Only drones exist: both orientations lack a princess.
        BeeStock dronesOnly = stock(concat(repeated(A, BeeUnitKind.DRONE, 1), repeated(B, BeeUnitKind.DRONE, 1)));
        BeeRoute missingPrincess = BeeRoutePlanner.plan(catalog, dronesOnly, T, BeeSourcePolicy.none());
        assertFalse(missingPrincess.found());
        assertTrue(missingPrincess.missing().contains("missingPrincess:" + A.canonical()));
        assertTrue(missingPrincess.missing().contains("missingPrincess:" + B.canonical()));

        // An actionable unit whose species is null is ignored and reported with 104.
        BeeUnit unknown = BeeUnit.unknownSpecies(ItemKey.of("test:unknown", 0, ""), BeeUnitKind.PRINCESS,
                BeeGenome.empty(), BeeEvidence.observed("test", "v1", 7L, Confidence.OBSERVED, ""));
        BeeRoute unknownIgnored = BeeRoutePlanner.plan(catalog, BeeStock.of(List.of(unknown), List.of()), T,
                BeeSourcePolicy.none());
        assertFalse(unknownIgnored.found());
        assertTrue(unknownIgnored.hasDiagnostic(BeeDiagnostics.IDENTITY_UNKNOWN));
        assertTrue(unknownIgnored.hasDiagnostic(BeeDiagnostics.NO_ROUTE));

        // A syntactically valid species id not present in the catalog is also excluded with 104.
        BeeStock foreign = stock(concat(repeated(X, BeeUnitKind.PRINCESS, 1), repeated(B, BeeUnitKind.DRONE, 1)));
        BeeRoute foreignIgnored = BeeRoutePlanner.plan(catalog, foreign, T, BeeSourcePolicy.none());
        assertFalse(foreignIgnored.found());
        assertTrue(foreignIgnored.hasDiagnostic(BeeDiagnostics.IDENTITY_UNKNOWN));
        assertTrue(foreignIgnored.diagnostics().stream()
                .anyMatch(diagnostic -> diagnostic.detail().equals("stockUnknownSpeciesIgnored")));

        // Unknown target species is never guessed into the catalog.
        BeeRoute unknownTarget = BeeRoutePlanner.plan(catalog, stock(repeated(A, BeeUnitKind.QUEEN, 1)), X,
                BeeSourcePolicy.none());
        assertFalse(unknownTarget.found());
        assertTrue(unknownTarget.hasDiagnostic(BeeDiagnostics.IDENTITY_UNKNOWN));
        assertTrue(unknownTarget.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertTrue(unknownTarget.missing().contains("unknownTarget:" + X.canonical()));

        // A declared species with no producing rule reports the missing rule.
        BeeCatalog noRule = catalog(List.of(A, T), List.of());
        BeeRoute noRuleRoute = BeeRoutePlanner.plan(noRule, stock(repeated(A, BeeUnitKind.PRINCESS, 1)), T,
                BeeSourcePolicy.none());
        assertFalse(noRuleRoute.found());
        assertTrue(noRuleRoute.missing().contains("missingRule:" + T.canonical()));
    }

    @Test
    void cyclesTerminateAndDepthNodeBudgetsAreHonoured() {
        // A <-> C cycle with no path to T must terminate with 106.
        List<BeeMutationRule> cyclicRules = List.of(rule(A, B, C), rule(C, B, A), rule(A, C, A), rule(B, C, B));
        BeeCatalog cyclic = catalog(List.of(A, B, C, T), cyclicRules);
        BeeStock cyclicStock = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 1), repeated(B, BeeUnitKind.DRONE, 1),
                repeated(C, BeeUnitKind.DRONE, 1)));
        BeeRoute noPath = BeeRoutePlanner.plan(cyclic, cyclicStock, T, BeeSourcePolicy.none());
        assertFalse(noPath.found());
        assertTrue(noPath.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertTrue(noPath.missing().contains("missingRule:" + T.canonical()));

        // Three-step chain A+B->C, C+D->E, E+F->T.
        List<BeeMutationRule> chainRules = List.of(rule(A, B, C), rule(C, D, E), rule(E, F, T));
        BeeCatalog chainCatalog = catalog(List.of(A, B, C, D, E, F, T), chainRules);
        BeeStock chainStock = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 1), repeated(B, BeeUnitKind.DRONE, 1),
                repeated(D, BeeUnitKind.DRONE, 1), repeated(F, BeeUnitKind.DRONE, 1)));
        BeeRoute full = BeeRoutePlanner.plan(chainCatalog, chainStock, T, BeeSourcePolicy.none());
        assertTrue(full.found());
        assertEquals(3, full.steps().size());
        assertTrue(full.steps().stream().allMatch(step -> !step.uncertain()));

        BeeRoute tooDeep = BeeRoutePlanner.plan(chainCatalog, chainStock, T, BeeSourcePolicy.none(),
                new BeeRoutePlanner.Limits(2, 100, 4));
        assertFalse(tooDeep.found());
        assertTrue(tooDeep.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertTrue(tooDeep.missing().contains("searchLimitReached"));
        assertFalse(tooDeep.uncertainties().contains("searchBudgetExhausted"));

        BeeRoute nodeBudget = BeeRoutePlanner.plan(chainCatalog, chainStock, T, BeeSourcePolicy.none(),
                new BeeRoutePlanner.Limits(8, 1, 4));
        assertFalse(nodeBudget.found());
        assertTrue(nodeBudget.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertTrue(nodeBudget.uncertainties().contains("searchBudgetExhausted"));
        assertTrue(nodeBudget.missing().contains("searchLimitReached"));

        assertEquals(8, BeeRoutePlanner.Limits.defaults().maxDepth());
        assertEquals(512, BeeRoutePlanner.Limits.defaults().maxNodes());
        assertEquals(16, BeeRoutePlanner.Limits.defaults().maxRoutes());
        assertThrows(IllegalArgumentException.class, () -> new BeeRoutePlanner.Limits(0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new BeeRoutePlanner.Limits(65, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new BeeRoutePlanner.Limits(1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new BeeRoutePlanner.Limits(1, 100_001, 1));
        assertThrows(IllegalArgumentException.class, () -> new BeeRoutePlanner.Limits(1, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new BeeRoutePlanner.Limits(1, 1, 257));
    }

    @Test
    void partialAndUnavailableCatalogsPropagateStatusDiagnosticsAndUncertainty() {
        BeeDiagnostic missingMod = BeeDiagnostics.of(BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE, "optionalModAbsent:forestry");
        BeeCatalog unavailable = BeeCatalog.empty(SourceStatus.UNAVAILABLE, List.of(missingMod));
        BeeStock someStock = stock(repeated(A, BeeUnitKind.QUEEN, 2));
        BeeRoute unavailableRoute = BeeRoutePlanner.plan(unavailable, someStock, A, BeeSourcePolicy.none());
        assertFalse(unavailableRoute.found());
        assertTrue(unavailableRoute.hasDiagnostic(BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE));
        assertTrue(unavailableRoute.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertTrue(unavailableRoute.missing().contains("catalogUnavailable:UNAVAILABLE"));

        BeeCatalog disabled = BeeCatalog.empty(SourceStatus.DISABLED, List.of());
        BeeRoute disabledRoute = BeeRoutePlanner.plan(disabled, someStock, A, BeeSourcePolicy.none());
        assertFalse(disabledRoute.found());
        assertTrue(disabledRoute.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertTrue(disabledRoute.missing().contains("catalogUnavailable:DISABLED"));

        BeeDiagnostic partialDiag = BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "memberMissing:getBaseChance");
        BeeCatalog partial = new BeeCatalog(List.of(A, B, C), List.of(rule(A, B, C)), List.of(),
                Map.of("test", "v1"), SourceStatus.PARTIAL, List.of(partialDiag));
        BeeRoute partialRoute = BeeRoutePlanner.plan(partial, stock(concat(
                repeated(A, BeeUnitKind.PRINCESS, 2), repeated(B, BeeUnitKind.DRONE, 2))), C, BeeSourcePolicy.none());
        assertTrue(partialRoute.found());
        assertTrue(partialRoute.hasDiagnostic(BeeDiagnostics.REFLECTION_DEGRADED));
        assertFalse(partialRoute.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        assertTrue(partialRoute.uncertainties().contains("catalogPartial"));
    }

    @Test
    void strictPolicyAnnotatesLastSourceRiskWithoutHidingAFeasibleRoute() {
        BeeCatalog catalog = catalog(List.of(A, B, C), List.of(rule(A, B, C)));
        BeeStock lastOfEach = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 1), repeated(B, BeeUnitKind.DRONE, 1)));
        BeeRoute permissive = BeeRoutePlanner.plan(catalog, lastOfEach, C, BeeSourcePolicy.none());
        assertTrue(permissive.found());
        assertTrue(permissive.uncertainties().isEmpty());
        assertFalse(permissive.hasDiagnostic(BeeDiagnostics.LAST_SOURCE_PROTECTED));

        BeeRoute strict = BeeRoutePlanner.plan(catalog, lastOfEach, C, BeeSourcePolicy.strict());
        assertTrue(strict.found());
        assertEquals(1, strict.steps().size());
        assertTrue(strict.hasDiagnostic(BeeDiagnostics.LAST_SOURCE_PROTECTED));
        assertTrue(hasToken(strict.uncertainties(), "guard:RTS-BEES-107:keepLastPrincess:" + A.canonical()));
        assertTrue(hasToken(strict.uncertainties(), "guard:RTS-BEES-107:keepLastDrone:" + B.canonical()));
        assertFalse(strict.hasDiagnostic(BeeDiagnostics.NO_ROUTE));
        // Two of each keep one of each after the step, so strict policy is clean.
        BeeRoute safe = BeeRoutePlanner.plan(catalog, stock(concat(
                repeated(A, BeeUnitKind.PRINCESS, 2), repeated(B, BeeUnitKind.DRONE, 2))), C, BeeSourcePolicy.strict());
        assertTrue(safe.found());
        assertFalse(safe.hasDiagnostic(BeeDiagnostics.LAST_SOURCE_PROTECTED));
        assertTrue(safe.uncertainties().isEmpty());
    }

    @Test
    void tieBreakingIsStableAndRepeatedPlansAreIdentical() {
        BeeMutationRule ruleAB = rule(A, B, T);
        BeeMutationRule ruleCD = rule(C, D, T);
        BeeCatalog catalog = catalog(List.of(A, B, C, D, T), List.of(ruleCD, ruleAB));
        BeeStock stock = stock(concat(repeated(A, BeeUnitKind.PRINCESS, 2), repeated(B, BeeUnitKind.DRONE, 2),
                repeated(C, BeeUnitKind.PRINCESS, 2), repeated(D, BeeUnitKind.DRONE, 2)));
        BeeRoute first = BeeRoutePlanner.plan(catalog, stock, T, BeeSourcePolicy.strict());
        BeeRoute second = BeeRoutePlanner.plan(catalog, stock, T, BeeSourcePolicy.strict());
        assertTrue(first.found());
        assertEquals("forestry:speciesA+forestry:speciesB->forestry:speciesT", first.steps().get(0).ruleSignature());
        assertEquals(first.steps().stream().map(BeeRouteStep::ruleSignature).toList(),
                second.steps().stream().map(BeeRouteStep::ruleSignature).toList());
        assertEquals(first.uncertainties(), second.uncertainties());
        assertEquals(first.catalogVersion(), second.catalogVersion());

        assertThrows(NullPointerException.class, () -> BeeRoutePlanner.plan(null, stock, T, BeeSourcePolicy.none()));
        assertThrows(NullPointerException.class, () -> BeeRoutePlanner.plan(catalog, null, T, BeeSourcePolicy.none()));
        assertThrows(NullPointerException.class, () -> BeeRoutePlanner.plan(catalog, stock, null, BeeSourcePolicy.none()));
        assertThrows(NullPointerException.class, () -> BeeRoutePlanner.plan(catalog, stock, T, null));
        assertThrows(NullPointerException.class, () -> BeeRoutePlanner.plan(catalog, stock, T, BeeSourcePolicy.none(), null));
    }
}
