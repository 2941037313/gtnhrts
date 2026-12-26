package com.gtnhrts.rts.addons.research.thaum;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ResearchSolverTest {
    private static ResearchObservation obs(ResearchPaper paper, ResearchRules rules) {
        return ResearchFixtures.observation(paper, rules);
    }

    @Test
    void alreadyConnectedPaperCompletesWithoutMovesOrConsumption() {
        ResearchObservation observation = obs(ResearchFixtures.chain("done", 2,
                Map.of(0, "ignis", 1, "ignis"), Set.of(0, 1), Map.of("ignis", 3), ResearchRules.SUPPORTED_PROFILE),
                ResearchFixtures.ignisChain(true));
        ResearchPlan plan = ResearchSolver.solve(observation, ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.COMPLETE, plan.status());
        assertTrue(plan.actionable());
        assertTrue(plan.moves().isEmpty());
        assertTrue(plan.proof().contains("goal.alreadyConnected"));
        assertTrue(plan.proof().contains("balance.unchanged"));
        assertEquals(0, plan.stats().clicks());
        assertTrue(ResearchPlanVerifier.verify(observation, plan).valid());
    }

    @Test
    void choosesOneDirectPlacementAndDeterministicallyRepeatsMinimumClicks() {
        ResearchRules rules = ResearchFixtures.ignisChain(true);
        ResearchObservation observation = obs(ResearchFixtures.directGap(Map.of("ignis", 2)), rules);
        ResearchPlan plan = ResearchSolver.solve(observation, ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.READY, plan.status());
        assertEquals(1, plan.moves().size());
        assertEquals(ResearchMove.place("ignis", ResearchFixtures.pos(1)), plan.moves().get(0));
        assertEquals(1, plan.stats().clicks());
        assertEquals(1, plan.stats().placedNodes());
        assertEquals(0, plan.stats().combinedNodes());
        assertTrue(plan.proof().contains("cost.optimality=minimal-within-allowed-actions"));
        assertTrue(plan.proof().contains("balance.verified"));
        ResearchPlan again = ResearchSolver.solve(observation, ResearchFixtures.STANDARD);
        assertEquals(plan, again);
        ResearchPlanVerifier.Verification check = ResearchPlanVerifier.verify(observation, plan);
        assertTrue(check.valid());
        assertEquals(1, check.finalPoolTotal(), "only the single placed aspect is consumed");
    }

    @Test
    void synthesizesAbsentBridgeAspectFromOwnedBalanceThenPlacesIt() {
        ResearchRules rules = ResearchFixtures.bridgeRules(true);
        ResearchObservation observation = obs(ResearchFixtures.synthesisGap(Map.of("ignis", 2, "aqua", 1)), rules);
        ResearchPlan plan = ResearchSolver.solve(observation, ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.READY, plan.status());
        assertEquals(List.of(ResearchMove.combine("ignis", "aqua", "lux"), ResearchMove.place("lux", ResearchFixtures.pos(1))),
                plan.moves());
        assertEquals(2, plan.stats().clicks());
        assertEquals(1, plan.stats().combinedNodes());
        assertEquals(1, plan.stats().placedNodes());
        ResearchPlanVerifier.Verification check = ResearchPlanVerifier.verify(observation, plan);
        assertTrue(check.valid(), check.violations().toString());
        assertEquals(Map.of("ignis", 1), check.finalObservation().paper().aspects());
    }

    @Test
    void directOwnedBridgeWinsOverLongerSynthesizeThenPlacePlan() {
        ResearchRules rules = ResearchFixtures.bridgeRules(true);
        ResearchObservation observation = obs(ResearchFixtures.synthesisGap(Map.of("lux", 1, "ignis", 1, "aqua", 1)), rules);
        ResearchPlan plan = ResearchSolver.solve(observation, ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.READY, plan.status());
        assertEquals(List.of(ResearchMove.place("lux", ResearchFixtures.pos(1))), plan.moves());
        assertEquals(1, plan.stats().clicks());
        assertTrue(ResearchPlanVerifier.verify(observation, plan).valid());
    }

    @Test
    void multiplePlacementsFollowVisibleOrderAndBothMustPassReadBack() {
        ResearchObservation observation = obs(ResearchFixtures.twoStepGap(Map.of("ignis", 2)),
                ResearchFixtures.ignisChain(true));
        ResearchPlan plan = ResearchSolver.solve(observation, ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.READY, plan.status());
        assertEquals(List.of(ResearchMove.place("ignis", ResearchFixtures.pos(1)),
                ResearchMove.place("ignis", ResearchFixtures.pos(2))), plan.moves());
        assertEquals(2, plan.stats().clicks());
        ResearchPlanVerifier.Verification check = ResearchPlanVerifier.verify(observation, plan);
        assertTrue(check.valid());
        assertEquals(0, check.finalPoolTotal());
        assertEquals(2, check.placements());
    }

    @Test
    void reportsUnsolvableOnlyAfterExhaustingTheReachableSpaceWithoutInventingAspects() {
        ResearchObservation observation = obs(ResearchFixtures.directGap(Map.of()),
                ResearchFixtures.ignisChain(true));
        ResearchPlan plan = ResearchSolver.solve(observation, ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.UNSOLVABLE, plan.status());
        assertTrue(plan.moves().isEmpty());
        assertTrue(plan.proof().isEmpty());
        assertTrue(plan.whyNot().contains("search.exhausted"));
        assertFalse(plan.actionable());
        assertTrue(plan.stats().expansions() > 0);
        assertTrue(ResearchPlanVerifier.verify(observation, plan).violations().contains("plan.notActionable"));
    }

    @Test
    void budgetExhaustionIsIncompleteNotUnsolvableAndCarriesNoMoves() {
        ResearchObservation observation = obs(ResearchFixtures.synthesisGap(Map.of("ignis", 2, "aqua", 1)),
                ResearchFixtures.bridgeRules(true));
        ResearchPlan tiny = ResearchSolver.solve(observation, new ResearchBudget(1, 10, 10, 10));
        assertEquals(ResearchPlanStatus.BUDGET_EXHAUSTED, tiny.status());
        assertTrue(tiny.moves().isEmpty());
        assertTrue(tiny.proof().isEmpty());
        assertTrue(tiny.whyNot().contains("budget.expansions"));
        assertNotEquals(ResearchPlanStatus.UNSOLVABLE, tiny.status());
        ResearchPlan noClicks = ResearchSolver.solve(observation, new ResearchBudget(100, 10, 0, 10));
        assertEquals(ResearchPlanStatus.BUDGET_EXHAUSTED, noClicks.status());
        assertTrue(noClicks.whyNot().contains("budget.clicks"));
        ResearchPlan noPlace = ResearchSolver.solve(observation, new ResearchBudget(100, 10, 10, 0));
        assertEquals(ResearchPlanStatus.BUDGET_EXHAUSTED, noPlace.status());
        assertTrue(noPlace.whyNot().contains("budget.placedNodes"));
        ResearchPlan noDepth = ResearchSolver.solve(observation, new ResearchBudget(100, 0, 10, 10));
        assertEquals(ResearchPlanStatus.BUDGET_EXHAUSTED, noDepth.status());
        assertTrue(noDepth.whyNot().contains("budget.depth"));
    }

    @Test
    void unknownVersionMissingObservationIncompleteRulesAndUnknownAspectsFailClosed() {
        ResearchPaper paper = ResearchFixtures.synthesisGap(Map.of("ignis", 2, "aqua", 1));
        ResearchRules unknown = ResearchFixtures.rules("thaum-other-version", true,
                List.of("ignis", "aqua", "lux"), List.of(), List.of());
        ResearchPaper unknownPaper = ResearchFixtures.chain("unknown-profile", 3,
                Map.of(0, "ignis", 2, "aqua"), Set.of(0, 2), Map.of("ignis", 2, "aqua", 1), "thaum-other-version");
        ResearchPlan unsupportedProfile = ResearchSolver.solve(obs(unknownPaper, unknown), ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.UNSUPPORTED, unsupportedProfile.status());
        assertTrue(unsupportedProfile.whyNot().contains("profile.unsupported"));

        ResearchRules supported = ResearchFixtures.bridgeRules(true);
        ResearchPlan missing = ResearchSolver.solve(null, ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.UNSUPPORTED, missing.status());
        assertTrue(missing.whyNot().contains("observation.missing"));
        ResearchObservation wrongScreen = ResearchObservation.unavailable("win-1", ResearchFixtures.window(7), 100L,
                ResearchInterfaceState.WRONG_SCREEN);
        ResearchPlan notReady = ResearchSolver.solve(wrongScreen, ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.UNSUPPORTED, notReady.status());
        assertTrue(notReady.whyNot().contains("observation.notReady"));

        ResearchObservation incomplete = obs(paper, ResearchFixtures.bridgeRules(false));
        ResearchPlan noProof = ResearchSolver.solve(incomplete, ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.NO_PROOF, noProof.status());
        assertTrue(noProof.moves().isEmpty());
        assertTrue(noProof.whyNot().contains("rules.incomplete"));

        ResearchRules limited = ResearchFixtures.rules(true, List.of("ignis", "aqua"),
                List.of(ResearchFixtures.compatible("ignis", "ignis")), List.of());
        ResearchObservation unknownAspect = obs(ResearchFixtures.chain("mystery", 3,
                Map.of(0, "ignis", 2, "ignis"), Set.of(0, 2), Map.of("mystery", 1), ResearchRules.SUPPORTED_PROFILE), limited);
        ResearchPlan unsupportedAspect = ResearchSolver.solve(unknownAspect, ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.UNSUPPORTED, unsupportedAspect.status());
        assertTrue(unsupportedAspect.whyNot().contains("aspects.unknown"));
        assertTrue(unsupportedAspect.moves().isEmpty());

        ResearchPaper wrongProfile = ResearchFixtures.chain("wrong-profile", 3,
                Map.of(0, "ignis", 2, "aqua"), Set.of(0, 2), Map.of("ignis", 2, "aqua", 1), "different-paper-profile");
        ResearchPlan paperMismatch = ResearchSolver.solve(obs(wrongProfile, supported), ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.UNSUPPORTED, paperMismatch.status());
        assertTrue(paperMismatch.whyNot().contains("paper.profile.mismatch"));
    }

    @Test
    void cooperativeCancellationStopsBeforeProducingAnyMove() {
        ResearchObservation observation = obs(ResearchFixtures.synthesisGap(Map.of("ignis", 2, "aqua", 1)),
                ResearchFixtures.bridgeRules(true));
        ResearchPlan cancelled = ResearchSolver.solve(observation, ResearchFixtures.STANDARD, () -> true);
        assertEquals(ResearchPlanStatus.CANCELLED, cancelled.status());
        assertTrue(cancelled.moves().isEmpty());
        assertTrue(cancelled.whyNot().contains("cancelled"));
        ResearchPlan throwing = ResearchSolver.solve(observation, ResearchFixtures.STANDARD, () -> {
            throw new IllegalStateException("fixture-secret-cancel-text");
        });
        assertEquals(ResearchPlanStatus.CANCELLED, throwing.status());
        assertTrue(throwing.whyNot().stream().noneMatch(v -> v.contains("secret")));
    }
}
