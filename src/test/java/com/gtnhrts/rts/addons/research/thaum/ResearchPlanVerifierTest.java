package com.gtnhrts.rts.addons.research.thaum;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ResearchPlanVerifierTest {
    private static final ResearchRules RULES = ResearchFixtures.bridgeRules(true);
    private static final ResearchObservation OBS = ResearchFixtures.observation(
            ResearchFixtures.synthesisGap(Map.of("ignis", 2, "aqua", 1)), RULES);

    @Test
    void replaysEveryMoveChecksBalanceAndEndsOnlyWhenGoalIsConnected() {
        ResearchPlan plan = ResearchSolver.solve(OBS, ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.READY, plan.status());
        ResearchPlanVerifier.Verification check = ResearchPlanVerifier.verify(OBS, plan);
        assertTrue(check.valid(), check.violations().toString());
        assertEquals(List.of(), check.violations());
        assertEquals(1, check.placements());
        assertEquals(1, check.combinations());
        assertEquals(1, check.finalPoolTotal());
        assertNotNull(check.finalObservation());
        assertTrue(ResearchPlanVerifier.isGoalConnected(check.finalObservation().paper(), RULES));
        ResearchObservation manual = ResearchModel.apply(ResearchModel.apply(OBS, plan.moves().get(0)), plan.moves().get(1));
        assertEquals(manual.paper(), check.finalObservation().paper());
    }

    @Test
    void rejectsUnfinishedGoalExtraActionsAndPlausibleButUnprovenPlacement() {
        ResearchPlan valid = ResearchSolver.solve(OBS, ResearchFixtures.STANDARD);
        ResearchPlan unfinished = new ResearchPlan(ResearchPlanStatus.READY, List.of(valid.moves().get(0)),
                valid.proof(), List.of(), valid.budget(), valid.stats());
        ResearchPlanVerifier.Verification missing = ResearchPlanVerifier.verify(OBS, unfinished);
        assertFalse(missing.valid());
        assertTrue(missing.violations().contains("goal.not.connected"), missing.violations().toString());

        ResearchPlan extra = new ResearchPlan(ResearchPlanStatus.READY,
                List.of(valid.moves().get(0), valid.moves().get(1), ResearchMove.place("ignis", ResearchFixtures.pos(1))),
                valid.proof(), List.of(), valid.budget(), valid.stats());
        ResearchPlanVerifier.Verification afterGoal = ResearchPlanVerifier.verify(OBS, extra);
        assertFalse(afterGoal.valid());
        assertTrue(afterGoal.violations().contains("goal.reached.before.end"), afterGoal.violations().toString());

        ResearchPlan unproven = new ResearchPlan(ResearchPlanStatus.READY,
                List.of(ResearchMove.place("ignis", ResearchFixtures.pos(1))), List.of("bogus"), List.of(),
                valid.budget(), valid.stats());
        ResearchPlanVerifier.Verification rejected = ResearchPlanVerifier.verify(OBS, unproven);
        assertFalse(rejected.valid());
        assertTrue(rejected.violations().contains("goal.not.connected"), rejected.violations().toString());
    }

    @Test
    void completeRequiresActuallyConnectedPaperAndNonActionablePlansNeverVerifyAsExecutable() {
        ResearchPlan.Stats zero = new ResearchPlan.Stats(0, 1, 0, 0, 0, 0);
        ResearchPlan lie = new ResearchPlan(ResearchPlanStatus.COMPLETE, List.of(), List.of("claim"), List.of(),
                ResearchFixtures.STANDARD, zero);
        ResearchPlanVerifier.Verification disconnected = ResearchPlanVerifier.verify(OBS, lie);
        assertFalse(disconnected.valid());
        assertTrue(disconnected.violations().contains("goal.not.connected"));

        ResearchObservation already = ResearchFixtures.observation(
                ResearchFixtures.chain("done", 2, Map.of(0, "ignis", 1, "ignis"), Set.of(0, 1), Map.of(), ResearchRules.SUPPORTED_PROFILE),
                ResearchFixtures.ignisChain(true));
        ResearchPlan complete = ResearchSolver.solve(already, ResearchFixtures.STANDARD);
        assertEquals(ResearchPlanStatus.COMPLETE, complete.status());
        assertTrue(ResearchPlanVerifier.verify(already, complete).valid());

        ResearchPlan unsolvable = ResearchSolver.solve(ResearchFixtures.observation(
                ResearchFixtures.directGap(Map.of()), ResearchFixtures.ignisChain(true)), ResearchFixtures.STANDARD);
        ResearchPlanVerifier.Verification notActionable = ResearchPlanVerifier.verify(OBS, unsolvable);
        assertFalse(notActionable.valid());
        assertEquals(List.of("plan.notActionable"), notActionable.violations());
        assertFalse(ResearchPlanVerifier.verify(null, complete).valid());
        assertFalse(ResearchPlanVerifier.verify(OBS, null).valid());
        assertFalse(ResearchPlanVerifier.verify(ResearchObservation.unavailable("w", null, 0L,
                ResearchInterfaceState.UI_BUSY), complete).valid());
    }

    @Test
    void verifierReportsIllegalMoveIndexWithoutLeakingExceptionText() {
        ResearchPlan valid = ResearchSolver.solve(OBS, ResearchFixtures.STANDARD);
        List<ResearchMove> badMoves = new ArrayList<>(valid.moves());
        badMoves.add(ResearchMove.place("ignis", ResearchFixtures.pos(0)));
        ResearchPlan bad = new ResearchPlan(ResearchPlanStatus.READY, badMoves, List.of("p"), List.of(),
                valid.budget(), valid.stats());
        ResearchPlanVerifier.Verification result = ResearchPlanVerifier.verify(OBS, bad);
        assertFalse(result.valid());
        assertTrue(result.violations().stream().anyMatch(v -> v.equals("goal.reached.before.end")
                || v.startsWith("move.")));
        assertTrue(result.violations().stream().noneMatch(v -> v.contains("Exception") || v.contains("secret")));
    }
}
