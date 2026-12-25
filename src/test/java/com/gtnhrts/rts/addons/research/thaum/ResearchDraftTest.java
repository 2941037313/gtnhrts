package com.gtnhrts.rts.addons.research.thaum;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class ResearchDraftTest {
    private static ResearchObservation twoStep() {
        return ResearchFixtures.observation(ResearchFixtures.twoStepGap(Map.of("ignis", 2)),
                ResearchFixtures.ignisChain(true));
    }

    private static final class MemoryDraftStore implements ResearchDraftStore {
        final Map<String, ResearchDraft> saved = new LinkedHashMap<>();
        final List<ResearchDraft> saves = new ArrayList<>();
        int loads;
        boolean fail;

        @Override public Optional<ResearchDraft> load(String scope) {
            loads++;
            return Optional.ofNullable(saved.get(scope));
        }

        @Override public void save(ResearchDraft draft) {
            if (fail) throw new IllegalStateException("fixture-secret-store-text");
            saved.put(draft.scope(), draft);
            saves.add(draft);
        }
    }

    @Test
    void checkpointsOnlyVerifiedProgressAndNeverAutoLoadsOrReplaysADraft() {
        MemoryDraftStore store = new MemoryDraftStore();
        ResearchDraft stale = new ResearchDraft("world-0", "old-paper", 99L, ResearchPlanStatus.COMPLETE,
                List.of(), 7, "rts.research.thaum.status.complete");
        store.saved.put("world-0", stale);
        FakeResearchWorld world = new FakeResearchWorld(twoStep());
        ResearchDriver driver = new ResearchDriver(world, world, ResearchFixtures.STANDARD, store, "world-0");
        ResearchDriver.Outcome ready = driver.prepare();
        assertEquals(ResearchDriver.Status.READY, ready.status());
        assertEquals(0, store.loads, "loaded drafts are informational and are never auto-executed");
        assertEquals(1, store.saves.size());
        ResearchDraft first = store.saved.get("world-0");
        assertEquals("world-0", first.scope());
        assertEquals("paper-two", first.paperId());
        assertEquals(ResearchPlanStatus.READY, first.planStatus());
        assertEquals(2, first.remainingMoves().size());
        assertEquals(0, first.executedMoves());
        assertEquals("rts.research.thaum.status.ready", first.messageKey());
        assertEquals(0, world.applyCalls, "preparing/saving a draft never touches the game port");

        ResearchDriver.Outcome step = driver.step();
        assertEquals(ResearchDriver.Status.STEP_APPLIED, step.status());
        assertEquals(2, store.saves.size());
        ResearchDraft second = store.saved.get("world-0");
        assertEquals(ResearchPlanStatus.READY, second.planStatus());
        assertEquals(1, second.remainingMoves().size());
        assertEquals(ResearchMove.place("ignis", ResearchFixtures.pos(2)), second.remainingMoves().get(0));
        assertEquals(1, second.executedMoves());
        assertEquals(1, world.applyCalls);

        ResearchDriver.Outcome complete = driver.step();
        assertEquals(ResearchDriver.Status.COMPLETE, complete.status());
        assertEquals(3, store.saves.size());
        ResearchDraft done = store.saved.get("world-0");
        assertEquals(ResearchPlanStatus.COMPLETE, done.planStatus());
        assertTrue(done.remainingMoves().isEmpty());
        assertEquals(2, done.executedMoves());
        assertEquals(2, world.applyCalls);
        assertEquals(0, store.loads);

        driver.step();
        assertEquals(3, store.saves.size(), "terminal repeated calls do not rewrite a draft");
        assertThrows(UnsupportedOperationException.class, () -> first.remainingMoves().clear());
        assertThrows(IllegalArgumentException.class, () -> new ResearchDraft("world-0", "p", 1L,
                ResearchPlanStatus.UNSOLVABLE, List.of(), 0, "key"));
        assertThrows(IllegalArgumentException.class, () -> new ResearchDraft(" " + "bad", "p", 1L,
                ResearchPlanStatus.COMPLETE, List.of(), 0, "key"));
        assertThrows(IllegalArgumentException.class, () -> new ResearchDraft("world-0", "p", 1L,
                ResearchPlanStatus.COMPLETE, List.of(ResearchMove.place("ignis", ResearchFixtures.pos(1))), 0, "key"));
    }

    @Test
    void draftStoreFailureIsIsolatedDoesNotLeakAndNeverPreventsSafeVerification() {
        MemoryDraftStore store = new MemoryDraftStore();
        store.fail = true;
        FakeResearchWorld world = new FakeResearchWorld(twoStep());
        ResearchDriver driver = new ResearchDriver(world, world, ResearchFixtures.STANDARD, store, "world-0");
        ResearchDriver.Outcome ready = driver.prepare();
        assertEquals(ResearchDriver.Status.READY, ready.status());
        assertEquals(2, ready.plan().moves().size());
        assertTrue(ready.evidence().contains("draft.save.failed"));
        assertTrue(ready.evidence().stream().noneMatch(line -> line.contains("secret")));
        assertFalse(driver.replayHalted(), "a storage outage is not an action replay lock");
        assertEquals(0, world.applyCalls);
        ResearchDriver.Outcome step = driver.step();
        assertEquals(ResearchDriver.Status.STEP_APPLIED, step.status());
        assertTrue(step.evidence().contains("draft.save.failed"));
        assertEquals(1, world.applyCalls);
        assertEquals(0, store.saves.size());
        store.fail = false;
        ResearchDriver.Outcome complete = driver.step();
        assertEquals(ResearchDriver.Status.COMPLETE, complete.status());
        assertEquals(1, store.saves.size());
        assertEquals(ResearchPlanStatus.COMPLETE, store.saved.get("world-0").planStatus());
    }

    @Test
    void disabledOrIncompleteModuleDoesNotConstructADriverOrTouchTheDraftStore() {
        MemoryDraftStore store = new MemoryDraftStore();
        ResearchDraft existing = new ResearchDraft("world-0", "paper-two", 7L, ResearchPlanStatus.READY,
                List.of(ResearchMove.place("ignis", ResearchFixtures.pos(1))), 1, "rts.research.thaum.status.ready");
        store.saved.put("world-0", existing);
        FakeResearchWorld world = new FakeResearchWorld(twoStep());
        assertTrue(ThaumResearchModule.driver(false, world, world, ResearchFixtures.STANDARD).isEmpty());
        assertEquals(Optional.of(existing), store.load("world-0"));
        assertEquals(0, world.readCalls);
        assertEquals(0, world.applyCalls);
        assertEquals(1, store.loads);
        assertEquals(1, store.saved.size());
        assertEquals(ResearchReadResult.Status.DISABLED, ThaumResearchModule.read(false, world).status());
        assertEquals(0, world.readCalls, "the disabled gate returns before invoking the source");
        assertEquals(ResearchReadResult.Status.UNREADABLE, ThaumResearchModule.read(true, null).status());
        assertEquals(0, world.applyCalls);
    }
}
