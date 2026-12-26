package com.gtnhrts.rts.addons.research.thaum;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class ThaumResearchModuleTest {
    private static ResearchObservation bridgeObservation(boolean complete) {
        return ResearchFixtures.observation(ResearchFixtures.synthesisGap(Map.of("ignis", 2, "aqua", 1)),
                ResearchFixtures.bridgeRules(complete));
    }

    private static ResearchInteractionPort noOpPort() {
        return (move, before) -> new ResearchInteractionPort.ActionResult(
                ResearchInteractionPort.ActionStatus.PLAYER_TOOK_OVER, "");
    }

    @Test
    void moduleDefaultsOffAndMissingOrFailingDependencyStaysUnavailableWithoutThrowing() {
        assertFalse(ThaumResearchModule.DEFAULT_ENABLED);
        assertFalse(ResearchRules.SUPPORTED_PROFILE.contains(" "));
        assertEquals(ThaumResearchModule.Status.DISABLED, ThaumResearchModule.status(false, null));
        ResearchReadResult disabled = ThaumResearchModule.read(false, null);
        assertEquals(ResearchReadResult.Status.DISABLED, disabled.status());
        assertNull(disabled.observation());
        assertEquals("rts.research.thaum.module.disabled", disabled.messageKey());
        assertTrue(ThaumResearchModule.driver(false, null, null, ResearchFixtures.STANDARD).isEmpty());

        assertEquals(ThaumResearchModule.Status.UNAVAILABLE, ThaumResearchModule.status(true, null));
        ResearchReadResult missing = ThaumResearchModule.read(true, null);
        assertEquals(ResearchReadResult.Status.UNREADABLE, missing.status());
        assertEquals("rts.research.thaum.module.unavailable", missing.messageKey());
        assertTrue(ThaumResearchModule.driver(true, () -> null, null, ResearchFixtures.STANDARD).isEmpty());
        assertTrue(ThaumResearchModule.driver(true, () -> null, noOpPort(), null).isEmpty());

        ResearchObservationSource failing = () -> { throw new IllegalStateException("fixture-secret-source-text"); };
        assertEquals(ThaumResearchModule.Status.UNAVAILABLE, ThaumResearchModule.status(true, failing));
        ResearchReadResult error = ThaumResearchModule.read(true, failing);
        assertEquals(ResearchReadResult.Status.UNREADABLE, error.status());
        assertTrue(error.messageKey().startsWith("rts.research.thaum."));
        assertFalse(error.messageKey().contains("secret"));
        ResearchObservationSource nullResult = () -> null;
        assertEquals(ThaumResearchModule.Status.UNAVAILABLE, ThaumResearchModule.status(true, nullResult));

        ResearchObservationSource reportUnavailable = () -> ResearchReadResult.unavailable(
                ResearchReadResult.Status.WRONG_SCREEN, "rts.research.thaum.reason.unavailable");
        assertEquals(ThaumResearchModule.Status.UNAVAILABLE, ThaumResearchModule.status(true, reportUnavailable));
        assertEquals("rts.research.thaum.reason.unavailable", ThaumResearchModule.read(true, reportUnavailable).messageKey());
    }

    @Test
    void availableSourceProducesDriverButStillDoesNotImplyAnyGameAdapterExists() {
        ResearchObservation observation = bridgeObservation(true);
        ResearchObservationSource source = () -> ResearchReadResult.ready(observation);
        assertEquals(ThaumResearchModule.Status.READY, ThaumResearchModule.status(true, source));
        ResearchReadResult result = ThaumResearchModule.read(true, source);
        assertEquals(ResearchReadResult.Status.READY, result.status());
        assertEquals(observation, result.observation());
        Optional<ResearchDriver> driver = ThaumResearchModule.driver(true, source, noOpPort(), ResearchFixtures.STANDARD);
        assertTrue(driver.isPresent());
        ResearchDriver.Outcome ready = driver.orElseThrow().prepare();
        assertEquals(ResearchDriver.Status.READY, ready.status());
        assertEquals(2, ready.plan().moves().size());
    }

    @Test
    void readOnlyViewModelUsesKeysAndReportsProgressWithoutRunningAnything() {
        FakeResearchWorld world = new FakeResearchWorld(bridgeObservation(true));
        ResearchDriver driver = new ResearchDriver(world, world, ResearchFixtures.STANDARD);
        ResearchDriver.Outcome prepared = driver.prepare();
        ResearchUiModel.View ready = ResearchUiModel.view(prepared);
        assertEquals("rts.research.thaum.title", ready.titleKey());
        assertEquals("rts.research.thaum.status.ready", ready.statusKey());
        assertEquals("", ready.reasonKey());
        assertTrue(ready.available());
        assertTrue(ready.executable());
        assertEquals(2, ready.plannedSteps().size());
        assertTrue(ready.plannedSteps().get(0).startsWith("rts.research.thaum.step.combine "));
        assertTrue(ready.plannedSteps().get(1).startsWith("rts.research.thaum.step.place "));
        assertTrue(ready.plannedSteps().get(1).contains("lux"));
        assertEquals(0, world.applyCalls);
        assertEquals(1, world.readCalls);
        assertThrows(UnsupportedOperationException.class, () -> ready.plannedSteps().clear());

        ResearchDriver.Outcome after = driver.step();
        ResearchUiModel.View semi = ResearchUiModel.view(after);
        assertEquals("rts.research.thaum.status.ready", semi.statusKey());
        assertTrue(semi.executable());
        assertEquals(1, semi.plannedSteps().size());
        assertTrue(semi.plannedSteps().get(0).startsWith("rts.research.thaum.step.place "));
        ResearchDriver.Outcome complete = driver.step();
        ResearchUiModel.View done = ResearchUiModel.view(complete);
        assertEquals("rts.research.thaum.status.complete", done.statusKey());
        assertEquals("", done.reasonKey());
        assertTrue(done.available());
        assertFalse(done.executable());
        assertTrue(done.plannedSteps().isEmpty());
    }

    @Test
    void unavailableStoppedAndReplanViewsNeverClaimPlansAreExecutable() {
        assertEquals("rts.research.thaum.status.unavailable", ResearchUiModel.view(null).statusKey());
        assertFalse(ResearchUiModel.view(null).available());
        assertTrue(ResearchUiModel.view(null).plannedSteps().isEmpty());
        FakeResearchWorld world = new FakeResearchWorld(bridgeObservation(false));
        ResearchDriver driver = new ResearchDriver(world, world, ResearchFixtures.STANDARD);
        ResearchDriver.Outcome noProof = driver.prepare();
        ResearchUiModel.View denied = ResearchUiModel.view(noProof);
        assertEquals("rts.research.thaum.status.stopped", denied.statusKey());
        assertEquals("rts.research.thaum.reason.noProof", denied.reasonKey());
        assertFalse(denied.available());
        assertFalse(denied.executable());
        assertTrue(denied.plannedSteps().isEmpty());
        assertEquals(0, world.applyCalls);

        FakeResearchWorld changing = new FakeResearchWorld(bridgeObservation(true));
        ResearchDriver replanDriver = new ResearchDriver(changing, changing, ResearchFixtures.STANDARD);
        assertEquals(ResearchDriver.Status.READY, replanDriver.prepare().status());
        ResearchObservation current = changing.observation;
        changing.observation = ResearchModel.apply(current, ResearchMove.combine("ignis", "aqua", "lux"));
        ResearchDriver.Outcome replan = replanDriver.step();
        ResearchUiModel.View fresh = ResearchUiModel.view(replan);
        assertEquals(ResearchDriver.Status.REPLAN_REQUIRED, replan.status());
        assertEquals("rts.research.thaum.status.replan", fresh.statusKey());
        assertEquals("rts.research.thaum.reason.changed", fresh.reasonKey());
        assertTrue(fresh.available());
        assertTrue(fresh.executable());
        assertEquals(1, fresh.plannedSteps().size());
        assertEquals(0, changing.applyCalls);

        for (ResearchDriver.StopReason reason : ResearchDriver.StopReason.values()) {
            String key = ResearchUiModel.reasonKey(reason);
            if (reason == ResearchDriver.StopReason.NONE) assertEquals("", key);
            else assertTrue(key.startsWith("rts.research.thaum.reason."), reason.name());
        }
        assertTrue(ResearchUiModel.reasonKey(ResearchDriver.StopReason.REPLAY_HALTED).endsWith("replayHalted"));
    }
}
