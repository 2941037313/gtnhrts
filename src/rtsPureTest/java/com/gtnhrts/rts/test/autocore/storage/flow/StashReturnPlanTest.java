package com.gtnhrts.rts.test.autocore.storage.flow;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.autocore.storage.flow.FlowConstraints;
import com.gtnhrts.rts.autocore.storage.flow.FlowDecision;
import com.gtnhrts.rts.autocore.storage.flow.FlowKind;
import com.gtnhrts.rts.autocore.storage.flow.FlowObservation;
import com.gtnhrts.rts.autocore.storage.flow.FlowRequest;
import com.gtnhrts.rts.autocore.storage.flow.FlowState;
import com.gtnhrts.rts.autocore.storage.flow.FlowTerminal;
import com.gtnhrts.rts.autocore.storage.flow.StashRecord;
import com.gtnhrts.rts.autocore.storage.flow.StorageFlowPlanner;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P043 pure STASH/RETURN rules: authorized targets, stash order and record-limited fallback. */
final class StashReturnPlanTest {
    private final StorageFlowPlanner planner = new StorageFlowPlanner();
    private static final StorageId CHEST2 = new StorageId("v1/s/CHEST/0/9/64/9");
    private static final FlowState INITIAL = FlowState.initial();

    private static FlowState stateWith(String key, long amount) {
        return new FlowState(0, Map.of(key, amount), Map.of(), List.of(), List.of("r1"), true, false, "");
    }

    @Test
    void stashUsesExplicitTargetOrFirstAuthorizedListedSourceAndCompletes() {
        FlowRequest explicit = FlowTestSupport.request(FlowKind.STASH,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 6)), List.of(), List.of(CHEST2),
                FlowTestSupport.CHEST, List.of());
        FlowObservation obs = FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 20),
                FlowTestSupport.chest(FlowTestSupport.IRON, 0),
                FlowTestSupport.snapshot(CHEST2, Source.CONTAINER, Confidence.CONFIRMED,
                        List.of(FlowTestSupport.entry(CHEST2, 0, FlowTestSupport.IRON, 0, 64))));
        FlowDecision move = planner.next(explicit, INITIAL, obs);
        assertEquals(FlowDecision.Kind.MOVE, move.kind());
        assertEquals(FlowTestSupport.PLAYER, move.from());
        assertEquals(FlowTestSupport.CHEST, move.to(), "explicit target beats a listed source");
        assertEquals(6, move.amount());
        assertEquals(FlowTerminal.COMPLETED, planner.next(explicit,
                stateWith(FlowTestSupport.IRON.canonical(), 6), obs).terminal());

        FlowRequest auto = FlowTestSupport.request(FlowKind.STASH,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 6)), List.of(), List.of(CHEST2,
                        FlowTestSupport.CHEST), null, List.of());
        FlowDecision autoMove = planner.next(auto, INITIAL, obs);
        assertEquals(CHEST2, autoMove.to(), "stash picks in explicit sources order");
        assertEquals(6, autoMove.amount());
        assertEquals(FlowConstraints.defaults(FlowKind.STASH), autoMove.constraints());
    }

    @Test
    void stashRejectsVirtualOrMissingTargetsAndNeverInventsAnUnlistedStorage() {
        FlowRequest explicit = FlowTestSupport.request(FlowKind.STASH,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 2)), List.of(), List.of(),
                FlowTestSupport.CHEST, List.of());
        for (Source source : List.of(Source.AE2_TERMINAL, Source.LP_REQUEST_TABLE)) {
            FlowObservation obs = FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 20),
                    FlowTestSupport.snapshot(FlowTestSupport.CHEST, source, Confidence.CONFIRMED,
                            List.of(FlowTestSupport.entry(FlowTestSupport.CHEST, 0, FlowTestSupport.IRON, 0, 64))));
            FlowDecision refused = planner.next(explicit, INITIAL, obs);
            assertEquals(FlowTerminal.FAILED, refused.terminal(), source.name());
            assertEquals("RTS-INT-016", refused.errorCode(), source.name());
            assertNull(refused.to());
        }
        FlowRequest auto = FlowTestSupport.request(FlowKind.STASH,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 2)), List.of(), List.of(CHEST2), null, List.of());
        FlowDecision noStorages = planner.next(auto, INITIAL,
                FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 20),
                        FlowTestSupport.chest(FlowTestSupport.IRON, 0)));
        assertEquals(FlowTerminal.FAILED, noStorages.terminal());
        assertEquals("RTS-RES-003", noStorages.errorCode(), "CHEST2 is unlisted; CHEST was not requested");
        FlowObservation unknown = FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 20),
                FlowTestSupport.snapshot(CHEST2, Source.CONTAINER, Confidence.UNKNOWN,
                        List.of(FlowTestSupport.entry(CHEST2, 0, FlowTestSupport.IRON, 0, 64))));
        assertEquals(FlowTerminal.FAILED, planner.next(auto, INITIAL, unknown).terminal());
    }

    @Test
    void returnProcessesStashesInOrderWithPerStashAmountsAndPlayerStockLimit() {
        StashRecord first = new StashRecord("s1", FlowTestSupport.CHEST, FlowTestSupport.IRON, 3, 0, 10L);
        StashRecord second = new StashRecord("s2", CHEST2, FlowTestSupport.IRON, 2, 0, 11L);
        FlowRequest request = FlowTestSupport.request(FlowKind.RETURN,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 5)), List.of(), List.of(), null,
                List.of(first, second));
        FlowObservation obs = FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 10),
                FlowTestSupport.chest(FlowTestSupport.IRON, 0),
                FlowTestSupport.snapshot(CHEST2, Source.CONTAINER, Confidence.CONFIRMED,
                        List.of(FlowTestSupport.entry(CHEST2, 0, FlowTestSupport.IRON, 0, 64))));
        FlowDecision firstMove = planner.next(request, INITIAL, obs);
        assertEquals(FlowDecision.Kind.MOVE, firstMove.kind());
        assertEquals(FlowTestSupport.PLAYER, firstMove.from());
        assertEquals(FlowTestSupport.CHEST, firstMove.to());
        assertEquals(FlowTestSupport.IRON, firstMove.item());
        assertEquals(3, firstMove.amount());
        FlowDecision secondMove = planner.next(request, stateWith(FlowTestSupport.IRON.canonical(), 3), obs);
        assertEquals(CHEST2, secondMove.to());
        assertEquals(2, secondMove.amount(), "already-returned first stash is not double counted");
        FlowDecision done = planner.next(request, stateWith(FlowTestSupport.IRON.canonical(), 5), obs);
        assertEquals(FlowTerminal.COMPLETED, done.terminal());
        assertEquals("", done.errorCode());
    }

    @Test
    void returnFallbackToExplicitTargetOnlyForUnavailableRecordedStorageAndNeverSkipsToLaterStash() {
        StashRecord first = new StashRecord("s1", FlowTestSupport.CHEST, FlowTestSupport.IRON, 3, 0, 10L);
        StashRecord second = new StashRecord("s2", CHEST2, FlowTestSupport.IRON, 2, 0, 11L);
        FlowRequest withFallback = FlowTestSupport.request(FlowKind.RETURN,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 5)), List.of(), List.of(), CHEST2,
                List.of(first, second));
        FlowObservation chestUnavailable = new FlowObservation(20L,
                List.of(FlowTestSupport.snapshot(CHEST2, Source.CONTAINER, Confidence.CONFIRMED,
                        List.of(FlowTestSupport.entry(CHEST2, 0, FlowTestSupport.IRON, 0, 64)))),
                FlowTestSupport.player(FlowTestSupport.IRON, 10), Set.of(FlowTestSupport.CHEST));
        FlowDecision fallback = planner.next(withFallback, INITIAL, chestUnavailable);
        assertEquals(FlowDecision.Kind.MOVE, fallback.kind());
        assertEquals(CHEST2, fallback.to());
        assertEquals(3, fallback.amount(), "explicit fallback target receives the unavailable stash's whole amount");

        FlowRequest noFallback = FlowTestSupport.request(FlowKind.RETURN,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 5)), List.of(), List.of(), null,
                List.of(first, second));
        FlowDecision blocked = planner.next(noFallback, INITIAL, chestUnavailable);
        assertEquals(FlowDecision.Kind.DONE, blocked.kind());
        assertEquals(FlowTerminal.FAILED, blocked.terminal(), "later CHEST2 stash is not returned out of order");
        assertEquals("RTS-RES-003", blocked.errorCode());
    }

    @Test
    void returnPartialPolicyUsesAvailablePlayerStockAndPreservesResidualEvidence() {
        StashRecord first = new StashRecord("s1", FlowTestSupport.CHEST, FlowTestSupport.IRON, 5, 0, 10L);
        FlowRequest request = FlowTestSupport.request(FlowKind.RETURN,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 5)), List.of(), List.of(), null, List.of(first));
        FlowObservation obs = FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 2),
                FlowTestSupport.chest(FlowTestSupport.IRON, 0));
        FlowDecision firstMove = planner.next(request, INITIAL, obs);
        assertEquals(2, firstMove.amount());
        FlowObservation emptied = FlowTestSupport.observation(21L, FlowTestSupport.player(FlowTestSupport.IRON, 0),
                FlowTestSupport.chest(FlowTestSupport.IRON, 2));
        FlowDecision partial = planner.next(request, stateWith(FlowTestSupport.IRON.canonical(), 2), emptied);
        assertEquals(FlowTerminal.PARTIAL, partial.terminal());
        assertFalse(partial.errorCode().isEmpty());

        FlowConstraints strict = new FlowConstraints(false, false, false, true, false, 8, 10);
        FlowRequest strictRequest = new FlowRequest("strict", FlowKind.RETURN,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 5)), List.of(), List.of(), null, List.of(first),
                List.of(), strict);
        FlowDecision zero = planner.next(strictRequest, INITIAL, obs);
        assertEquals(FlowTerminal.FAILED, zero.terminal());
        assertEquals("RTS-RES-002", zero.errorCode());
        assertEquals(0, zero.amount(), "strict shortage fails before any move");
    }

    @Test
    void returnNeverExceedsRecordedStashAndMissingLaterRecordedStorageIsPartialNotOverdraw() {
        StashRecord first = new StashRecord("s1", FlowTestSupport.CHEST, FlowTestSupport.IRON, 3, 0, 10L);
        StashRecord second = new StashRecord("s2", CHEST2, FlowTestSupport.IRON, 2, 0, 11L);
        FlowRequest overRequested = FlowTestSupport.request(FlowKind.RETURN,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 10)), List.of(), List.of(), null,
                List.of(first, second));
        FlowObservation bothAvailable = FlowTestSupport.observation(20L,
                FlowTestSupport.player(FlowTestSupport.IRON, 10),
                FlowTestSupport.chest(FlowTestSupport.IRON, 0),
                FlowTestSupport.snapshot(CHEST2, Source.CONTAINER, Confidence.CONFIRMED,
                        List.of(FlowTestSupport.entry(CHEST2, 0, FlowTestSupport.IRON, 0, 64))));
        FlowDecision firstMove = planner.next(overRequested, INITIAL, bothAvailable);
        assertEquals(3, firstMove.amount());
        FlowDecision secondMove = planner.next(overRequested,
                stateWith(FlowTestSupport.IRON.canonical(), 3), bothAvailable);
        assertEquals(2, secondMove.amount(), "second stash can only return its own recorded 2, never overdraw");
        FlowDecision exhausted = planner.next(overRequested,
                stateWith(FlowTestSupport.IRON.canonical(), 5), bothAvailable);
        assertEquals(FlowDecision.Kind.DONE, exhausted.kind());
        assertEquals(FlowTerminal.PARTIAL, exhausted.terminal());

        FlowObservation secondMissing = FlowTestSupport.observation(21L,
                FlowTestSupport.player(FlowTestSupport.IRON, 7), FlowTestSupport.chest(FlowTestSupport.IRON, 3));
        FlowDecision missing = planner.next(overRequested,
                stateWith(FlowTestSupport.IRON.canonical(), 3), secondMissing);
        assertEquals(FlowDecision.Kind.DONE, missing.kind());
        assertEquals(FlowTerminal.PARTIAL, missing.terminal(), "later missing recorded stash leaves residual in bag");
        assertEquals("RTS-RES-003", missing.errorCode());
    }

}
