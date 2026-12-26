package com.gtnhrts.rts.addons.research.thaum;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import org.junit.jupiter.api.Test;

final class ResearchDriverTest {
    private static ResearchObservation twoStep() {
        return ResearchFixtures.observation(ResearchFixtures.twoStepGap(Map.of("ignis", 2)),
                ResearchFixtures.ignisChain(true));
    }

    @Test
    void confirmsEachStepByReadbackCompletesAndNeverActsAgainAfterCompletion() {
        ResearchObservation initial = twoStep();
        FakeResearchWorld world = new FakeResearchWorld(initial);
        ResearchDriver driver = new ResearchDriver(world, world, ResearchFixtures.STANDARD);
        ResearchDriver.Outcome prepared = driver.prepare();
        assertEquals(ResearchDriver.Status.READY, prepared.status());
        assertEquals(ResearchDriver.State.READY, prepared.state());
        assertEquals(2, prepared.plan().moves().size());
        assertEquals(0, prepared.executedMoves());
        assertEquals(2, prepared.totalMoves());
        assertEquals(1, world.readCalls);
        assertEquals(0, world.applyCalls);
        assertEquals("rts.research.thaum.status.ready", prepared.messageKey());
        assertTrue(prepared.evidence().contains("plan.READY"));

        ResearchDriver.Outcome first = driver.step();
        assertEquals(ResearchDriver.Status.STEP_APPLIED, first.status());
        assertEquals(ResearchDriver.State.READY, first.state());
        assertEquals(1, first.executedMoves());
        assertEquals(2, first.totalMoves());
        assertEquals(1, first.plan().moves().size());
        assertEquals(1, world.applyCalls);
        assertEquals(ResearchMove.place("ignis", ResearchFixtures.pos(1)), world.lastMove);
        assertEquals(initial, world.lastBefore, "the port receives the exact before observation");
        assertEquals(3, world.readCalls, "prepare, pre-step and post-step reads");
        assertFalse(driver.replayHalted());
        assertTrue(first.evidence().contains("step.1.PLACE"));
        assertTrue(first.evidence().contains("action.APPLIED"));
        assertTrue(first.evidence().contains("step.confirmed"));

        ResearchDriver.Outcome second = driver.step();
        assertEquals(ResearchDriver.Status.COMPLETE, second.status());
        assertEquals(ResearchDriver.State.COMPLETE, second.state());
        assertEquals(2, second.executedMoves());
        assertEquals(2, second.totalMoves());
        assertEquals(ResearchPlanStatus.COMPLETE, second.plan().status());
        assertTrue(second.plan().moves().isEmpty());
        assertTrue(ResearchPlanVerifier.isGoalConnected(world.observation.paper(), world.observation.rules()));
        assertEquals(2, world.applyCalls);
        assertEquals(ResearchMove.place("ignis", ResearchFixtures.pos(2)), world.lastMove);
        assertEquals("rts.research.thaum.status.complete", second.messageKey());

        ResearchDriver.Outcome again = driver.step();
        assertEquals(ResearchDriver.Status.COMPLETE, again.status());
        assertEquals(2, world.applyCalls, "no action after complete");
        assertEquals(5, world.readCalls, "no extra observation after complete");
        assertSame(second, again, "the completed outcome is terminal and unchanged");
    }

    @Test
    void changedObservationDiscardsOldPlanReplansWithoutActingThenUsesOnlyTheFreshPlan() {
        ResearchObservation initial = twoStep();
        FakeResearchWorld world = new FakeResearchWorld(initial);
        ResearchDriver driver = new ResearchDriver(world, world, ResearchFixtures.STANDARD);
        assertEquals(ResearchDriver.Status.READY, driver.prepare().status());
        ResearchObservation changed = ResearchModel.apply(initial, ResearchMove.place("ignis", ResearchFixtures.pos(1)));
        world.observation = changed;
        ResearchDriver.Outcome replan = driver.step();
        assertEquals(ResearchDriver.Status.REPLAN_REQUIRED, replan.status());
        assertEquals(ResearchDriver.State.READY, replan.state());
        assertEquals(ResearchDriver.StopReason.STALE_PLAN_RECOMPUTED, replan.reason());
        assertEquals(0, world.applyCalls, "a drift detected before an action must never click the old plan");
        assertEquals(1, replan.plan().moves().size());
        assertEquals(ResearchMove.place("ignis", ResearchFixtures.pos(2)), replan.plan().moves().get(0));
        assertEquals(0, replan.executedMoves());
        assertEquals(1, replan.totalMoves());
        assertTrue(replan.evidence().contains("observation.changed"));
        assertEquals("rts.research.thaum.status.replan", replan.messageKey());

        ResearchDriver.Outcome complete = driver.step();
        assertEquals(ResearchDriver.Status.COMPLETE, complete.status());
        assertEquals(ResearchDriver.State.COMPLETE, complete.state());
        assertEquals(1, world.applyCalls);
        assertEquals(ResearchMove.place("ignis", ResearchFixtures.pos(2)), world.lastMove);
        assertEquals(1, complete.executedMoves());
        assertEquals(1, complete.totalMoves());
    }

    @Test
    void playerTakeoverStopsUnconfirmedActionLocksReplayAndRequiresExplicitManualReset() {
        FakeResearchWorld world = new FakeResearchWorld(twoStep());
        world.actionStatus = ResearchInteractionPort.ActionStatus.PLAYER_TOOK_OVER;
        ResearchDriver driver = new ResearchDriver(world, world, ResearchFixtures.STANDARD);
        assertEquals(ResearchDriver.Status.READY, driver.prepare().status());
        ResearchDriver.Outcome stopped = driver.step();
        assertEquals(ResearchDriver.Status.STOPPED, stopped.status());
        assertEquals(ResearchDriver.State.STOPPED, stopped.state());
        assertEquals(ResearchDriver.StopReason.ACTION_NOT_APPLIED, stopped.reason());
        assertNull(stopped.plan());
        assertEquals(0, stopped.executedMoves());
        assertEquals(2, stopped.totalMoves());
        assertEquals(1, world.applyCalls);
        assertEquals("rts.research.thaum.reason.actionNotApplied", stopped.messageKey());
        assertTrue(stopped.evidence().contains("action.unconfirmed"));
        assertTrue(driver.replayHalted());

        ResearchDriver.Outcome lockedStep = driver.step();
        assertEquals(ResearchDriver.StopReason.REPLAY_HALTED, lockedStep.reason());
        ResearchDriver.Outcome lockedPrepare = driver.prepare();
        assertEquals(ResearchDriver.StopReason.REPLAY_HALTED, lockedPrepare.reason());
        assertEquals(1, world.applyCalls);
        assertEquals(3, world.readCalls, "locked calls neither act nor re-observe automatically");

        driver.resetForManualReview();
        assertFalse(driver.replayHalted());
        world.actionStatus = ResearchInteractionPort.ActionStatus.APPLIED;
        ResearchDriver.Outcome fresh = driver.prepare();
        assertEquals(ResearchDriver.Status.READY, fresh.status());
        assertEquals(2, fresh.plan().moves().size(), "manual reset re-observes the unchanged table from scratch");
        assertEquals(1, world.applyCalls);
        assertEquals(ResearchDriver.Status.STEP_APPLIED, driver.step().status());
        assertEquals(2, world.applyCalls);
    }

    @Test
    void appliedButNoChangeOrUnexpectedReadbackIsNeverSuccessAndNeverAutoReplays() {
        FakeResearchWorld noChange = new FakeResearchWorld(twoStep());
        noChange.applyState = false;
        ResearchDriver first = new ResearchDriver(noChange, noChange, ResearchFixtures.STANDARD);
        assertEquals(ResearchDriver.Status.READY, first.prepare().status());
        ResearchDriver.Outcome stopped = first.step();
        assertEquals(ResearchDriver.Status.STOPPED, stopped.status());
        assertEquals(ResearchDriver.StopReason.READBACK_NO_CHANGE, stopped.reason());
        assertNull(stopped.plan());
        assertEquals(0, stopped.executedMoves());
        assertEquals(1, noChange.applyCalls);
        assertEquals("rts.research.thaum.reason.readback", stopped.messageKey());
        assertTrue(stopped.evidence().contains("readback.nochange"));
        assertEquals(ResearchDriver.StopReason.REPLAY_HALTED, first.step().reason());
        assertEquals(ResearchDriver.StopReason.REPLAY_HALTED, first.prepare().reason());
        assertEquals(1, noChange.applyCalls);
        assertEquals(3, noChange.readCalls);
        first.resetForManualReview();
        assertEquals(ResearchDriver.Status.READY, first.prepare().status(),
                "only explicit manual reset may re-plan after unchanged readback");
        assertEquals(1, noChange.applyCalls);

        ResearchObservation initial = twoStep();
        FakeResearchWorld unexpected = new FakeResearchWorld(initial);
        unexpected.replacementAfterAction = ResearchModel.apply(initial, ResearchMove.place("ignis", ResearchFixtures.pos(2)));
        ResearchDriver second = new ResearchDriver(unexpected, unexpected, ResearchFixtures.STANDARD);
        assertEquals(ResearchDriver.Status.READY, second.prepare().status());
        ResearchDriver.Outcome mismatch = second.step();
        assertEquals(ResearchDriver.StopReason.READBACK_UNEXPECTED, mismatch.reason());
        assertEquals(ResearchDriver.Status.STOPPED, mismatch.status());
        assertNull(mismatch.plan());
        assertEquals(1, unexpected.applyCalls);
        assertTrue(second.replayHalted());
        second.resetForManualReview();
        ResearchDriver.Outcome fitted = second.prepare();
        assertEquals(ResearchDriver.Status.READY, fitted.status());
        assertEquals(1, fitted.plan().moves().size(), "fresh observation is the only basis after manual reset");
        assertEquals(ResearchMove.place("ignis", ResearchFixtures.pos(1)), fitted.plan().moves().get(0));
        assertEquals(1, unexpected.applyCalls);
    }

    @Test
    void bridgeExceptionAndLostReadbackAfterAnAppliedActionFailClosedWithoutLeakingOrReplaying() {
        FakeResearchWorld throwing = new FakeResearchWorld(twoStep());
        throwing.throwOnApply = true;
        ResearchDriver first = new ResearchDriver(throwing, throwing, ResearchFixtures.STANDARD);
        assertEquals(ResearchDriver.Status.READY, first.prepare().status());
        ResearchDriver.Outcome failed = first.step();
        assertEquals(ResearchDriver.StopReason.ACTION_EXCEPTION, failed.reason());
        assertEquals(ResearchDriver.Status.STOPPED, failed.status());
        assertTrue(failed.evidence().contains("action.exception"));
        assertTrue(failed.evidence().stream().noneMatch(line -> line.contains("secret") || line.contains("Exception")));
        assertEquals("rts.research.thaum.reason.actionException", failed.messageKey());
        assertEquals(1, throwing.applyCalls);
        assertEquals(ResearchDriver.StopReason.REPLAY_HALTED, first.step().reason());
        assertEquals(1, throwing.applyCalls);

        FakeResearchWorld losingReadback = new FakeResearchWorld(twoStep());
        losingReadback.failReadBackAfterAction = true;
        ResearchDriver second = new ResearchDriver(losingReadback, losingReadback, ResearchFixtures.STANDARD);
        assertEquals(ResearchDriver.Status.READY, second.prepare().status());
        ResearchDriver.Outcome lost = second.step();
        assertEquals(ResearchDriver.StopReason.READBACK_UNAVAILABLE, lost.reason());
        assertEquals(ResearchDriver.Status.STOPPED, lost.status());
        assertNull(lost.plan());
        assertEquals(0, lost.executedMoves());
        assertEquals(1, losingReadback.applyCalls);
        assertTrue(losingReadback.observation.paper().occupiedAspects().containsKey(ResearchFixtures.pos(1)));
        assertTrue(lost.evidence().contains("readback.unavailable"));
        assertEquals(ResearchDriver.StopReason.REPLAY_HALTED, second.step().reason());
        assertEquals(ResearchDriver.StopReason.REPLAY_HALTED, second.prepare().reason());
        assertEquals(1, losingReadback.applyCalls, "even a possibly applied action is never replayed automatically");
        second.resetForManualReview();
        losingReadback.failReadBackAfterAction = false;
        ResearchDriver.Outcome resume = second.prepare();
        assertEquals(ResearchDriver.Status.READY, resume.status());
        assertEquals(1, resume.plan().moves().size(), "manual review sees the applied placement and replans only the rest");
        assertEquals(ResearchMove.place("ignis", ResearchFixtures.pos(2)), resume.plan().moves().get(0));
        assertEquals(ResearchDriver.Status.COMPLETE, second.step().status());
        assertEquals(2, losingReadback.applyCalls);
    }

    @Test
    void cancelUnavailableBudgetAndNoProofNeverSendAnActionAndReportHonestly() {
        FakeResearchWorld world = new FakeResearchWorld(twoStep());
        ResearchDriver driver = new ResearchDriver(world, world, ResearchFixtures.STANDARD);
        assertEquals(ResearchDriver.Status.READY, driver.prepare().status());
        ResearchDriver.Outcome cancelled = driver.cancel();
        assertEquals(ResearchDriver.Status.STOPPED, cancelled.status());
        assertEquals(ResearchDriver.StopReason.CANCELLED, cancelled.reason());
        assertNull(cancelled.plan());
        assertEquals(0, world.applyCalls);
        assertTrue(cancelled.evidence().contains("cancel"));
        ResearchDriver.Outcome afterCancel = driver.step();
        assertEquals(ResearchDriver.StopReason.CANCELLED, afterCancel.reason());
        assertEquals(0, world.applyCalls);
        world.throwOnRead = true;
        ResearchDriver.Outcome unavailable = driver.prepare();
        assertEquals(ResearchDriver.Status.STOPPED, unavailable.status());
        assertEquals(ResearchDriver.StopReason.SOURCE_UNAVAILABLE, unavailable.reason());
        assertFalse(driver.replayHalted(), "a read failure before any action is not an action replay lock");
        assertTrue(unavailable.evidence().contains("source.unavailable"));
        assertTrue(unavailable.evidence().stream().noneMatch(line -> line.contains("secret")));
        assertEquals("rts.research.thaum.reason.unavailable", unavailable.messageKey());
        assertEquals(0, world.applyCalls);
        world.throwOnRead = false;
        world.forcedRead = ResearchReadResult.unavailable(ResearchReadResult.Status.WRONG_SCREEN,
                "rts.research.thaum.module.unavailable");
        ResearchDriver.Outcome wrongScreen = driver.prepare();
        assertEquals(ResearchDriver.StopReason.SOURCE_UNAVAILABLE, wrongScreen.reason());
        assertEquals("rts.research.thaum.module.unavailable", wrongScreen.messageKey());
        assertEquals(0, world.applyCalls);

        FakeResearchWorld incompleteWorld = new FakeResearchWorld(ResearchFixtures.observation(
                ResearchFixtures.synthesisGap(Map.of("ignis", 2, "aqua", 1)), ResearchFixtures.bridgeRules(false)));
        ResearchDriver incomplete = new ResearchDriver(incompleteWorld, incompleteWorld, ResearchFixtures.STANDARD);
        ResearchDriver.Outcome noProof = incomplete.prepare();
        assertEquals(ResearchDriver.Status.STOPPED, noProof.status());
        assertEquals(ResearchDriver.StopReason.NO_PROOF, noProof.reason());
        assertEquals(ResearchPlanStatus.NO_PROOF, noProof.plan().status());
        assertEquals(0, incompleteWorld.applyCalls);
        assertFalse(incomplete.replayHalted());

        FakeResearchWorld complex = new FakeResearchWorld(ResearchFixtures.observation(
                ResearchFixtures.synthesisGap(Map.of("ignis", 2, "aqua", 1)), ResearchFixtures.bridgeRules(true)));
        ResearchDriver tight = new ResearchDriver(complex, complex, new ResearchBudget(1, 10, 10, 10));
        ResearchDriver.Outcome budget = tight.prepare();
        assertEquals(ResearchDriver.StopReason.BUDGET_EXHAUSTED, budget.reason());
        assertEquals(ResearchPlanStatus.BUDGET_EXHAUSTED, budget.plan().status());
        assertTrue(budget.plan().moves().isEmpty());
        assertEquals(0, complex.applyCalls);
        assertEquals(ResearchDriver.StopReason.BUDGET_EXHAUSTED, tight.step().reason());
        assertEquals(0, complex.applyCalls);
    }

    @Test
    void exhaustedBalanceOrUnknownScreenBeforeAnActionReplansOrStopsWithoutClicking() {
        ResearchObservation initial = twoStep();
        FakeResearchWorld depleted = new FakeResearchWorld(initial);
        ResearchDriver driver = new ResearchDriver(depleted, depleted, ResearchFixtures.STANDARD);
        assertEquals(ResearchDriver.Status.READY, driver.prepare().status());
        ResearchPaper oneLeft = ResearchFixtures.chain("paper-two", 4, Map.of(0, "ignis", 3, "ignis"),
                java.util.Set.of(0, 3), Map.of("ignis", 1), ResearchRules.SUPPORTED_PROFILE);
        depleted.observation = ResearchObservation.ready("win-1", ResearchFixtures.window(7), 101L,
                oneLeft, ResearchFixtures.ignisChain(true));
        ResearchDriver.Outcome exhausted = driver.step();
        assertEquals(ResearchDriver.Status.STOPPED, exhausted.status());
        assertEquals(ResearchDriver.StopReason.UNSOLVABLE, exhausted.reason());
        assertEquals(ResearchPlanStatus.UNSOLVABLE, exhausted.plan().status());
        assertTrue(exhausted.plan().moves().isEmpty());
        assertTrue(exhausted.evidence().contains("observation.changed"));
        assertEquals(0, depleted.applyCalls);
        assertFalse(driver.replayHalted());
        assertEquals(ResearchDriver.StopReason.UNSOLVABLE, driver.step().reason());
        assertEquals(0, depleted.applyCalls);

        FakeResearchWorld hidden = new FakeResearchWorld(initial);
        ResearchDriver second = new ResearchDriver(hidden, hidden, ResearchFixtures.STANDARD);
        assertEquals(ResearchDriver.Status.READY, second.prepare().status());
        hidden.forcedRead = ResearchReadResult.unavailable(ResearchReadResult.Status.WRONG_SCREEN,
                "rts.research.thaum.module.unavailable");
        ResearchDriver.Outcome unknown = second.step();
        assertEquals(ResearchDriver.Status.STOPPED, unknown.status());
        assertEquals(ResearchDriver.StopReason.SOURCE_UNAVAILABLE, unknown.reason());
        assertNull(unknown.plan());
        assertEquals("rts.research.thaum.module.unavailable", unknown.messageKey());
        assertEquals(0, hidden.applyCalls);
        assertTrue(unknown.evidence().contains("source.unavailable"));
        assertFalse(second.replayHalted(), "no action was sent, so no action replay lock is needed");
    }
}
