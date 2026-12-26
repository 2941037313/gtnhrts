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
import com.gtnhrts.rts.autocore.storage.flow.StorageFlowPlanner;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P043 pure FETCH/DEPOSIT rules: requested amount, source order, partial/unknown fail-closed. */
final class FetchDepositPlanTest {
    private final StorageFlowPlanner planner = new StorageFlowPlanner();
    private static final FlowState INITIAL = FlowState.initial();

    private static FlowState stateWith(String key, long amount) {
        return new FlowState(0, Map.of(key, amount), Map.of(), List.of(), List.of("r1"), true, false, "");
    }

    @Test
    void fetchMovesRequestedAmountFromSourceToPlayerAndCompletesAtReceiptedState() {
        FlowRequest request = FlowTestSupport.request(FlowKind.FETCH, List.of(ResourceAmount.items(FlowTestSupport.IRON, 8)),
                List.of(), List.of(FlowTestSupport.CHEST), null, List.of());
        FlowDecision move = planner.next(request, INITIAL,
                FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 0),
                        FlowTestSupport.chest(FlowTestSupport.IRON, 20)));
        assertEquals(FlowDecision.Kind.MOVE, move.kind());
        assertEquals(FlowTestSupport.CHEST, move.from());
        assertEquals(FlowTestSupport.PLAYER, move.to());
        assertEquals(FlowTestSupport.IRON, move.item());
        assertEquals(8, move.amount());
        assertEquals(FlowConstraints.defaults(FlowKind.FETCH), move.constraints());
        FlowDecision done = planner.next(request, stateWith(FlowTestSupport.IRON.canonical(), 8),
                FlowTestSupport.observation(21L, FlowTestSupport.player(FlowTestSupport.IRON, 8),
                        FlowTestSupport.chest(FlowTestSupport.IRON, 12)));
        assertEquals(FlowDecision.Kind.DONE, done.kind());
        assertEquals(FlowTerminal.COMPLETED, done.terminal());
        assertEquals("", done.errorCode());
        assertNull(done.from());
        assertEquals(0, done.amount());
    }

    @Test
    void fetchPrefersFirstCompleteSourceThenAllowsPartialOnlyWhenEnabled() {
        StorageId other = new StorageId("v1/s/CHEST/0/9/64/9");
        Source[] sources = {Source.CONTAINER, Source.CONTAINER};
        FlowRequest full = FlowTestSupport.request(FlowKind.FETCH, List.of(ResourceAmount.items(FlowTestSupport.IRON, 8)),
                List.of(), List.of(FlowTestSupport.CHEST, other), null, List.of());
        FlowDecision completeSource = planner.next(full, INITIAL,
                FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 0),
                        FlowTestSupport.chest(FlowTestSupport.IRON, 5),
                        FlowTestSupport.snapshot(other, Source.CONTAINER, Confidence.CONFIRMED,
                                List.of(FlowTestSupport.entry(other, 0, FlowTestSupport.IRON, 10, 64)))));
        assertEquals(other, completeSource.from(), "a later source with the full need wins over a short earlier source");
        assertEquals(8, completeSource.amount());

        FlowConstraints partial = new FlowConstraints(true, false, false, true, false, 8, 10);
        FlowRequest partialRequest = new FlowRequest("partial", FlowKind.FETCH,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 8)), List.of(),
                List.of(FlowTestSupport.CHEST, other), null, List.of(), List.of(), partial);
        FlowObservation shortBoth = FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 0),
                FlowTestSupport.chest(FlowTestSupport.IRON, 5),
                FlowTestSupport.snapshot(other, Source.CONTAINER, Confidence.CONFIRMED,
                        List.of(FlowTestSupport.entry(other, 0, FlowTestSupport.IRON, 5, 64))));
        FlowDecision firstPartial = planner.next(partialRequest, INITIAL, shortBoth);
        assertEquals(FlowTestSupport.CHEST, firstPartial.from());
        assertEquals(5, firstPartial.amount());
        FlowDecision leftover = planner.next(partialRequest, stateWith(FlowTestSupport.IRON.canonical(), 5),
                FlowTestSupport.observation(21L, FlowTestSupport.player(FlowTestSupport.IRON, 5),
                        FlowTestSupport.chest(FlowTestSupport.IRON, 0),
                        FlowTestSupport.snapshot(other, Source.CONTAINER, Confidence.CONFIRMED,
                                List.of(FlowTestSupport.entry(other, 0, FlowTestSupport.IRON, 0, 64)))));
        assertEquals(FlowDecision.Kind.DONE, leftover.kind());
        assertEquals(FlowTerminal.PARTIAL, leftover.terminal());
        assertFalse(leftover.errorCode().isEmpty());
    }

    @Test
    void fetchShortageWithPartialDisabledFailsBeforeAnyMoveAndUnknownSourceNeverCounts() {
        FlowRequest strict = FlowTestSupport.request(FlowKind.FETCH, List.of(ResourceAmount.items(FlowTestSupport.IRON, 8)),
                List.of(), List.of(FlowTestSupport.CHEST), null, List.of());
        FlowDecision fail = planner.next(strict, INITIAL,
                FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 0),
                        FlowTestSupport.chest(FlowTestSupport.IRON, 5)));
        assertEquals(FlowDecision.Kind.DONE, fail.kind());
        assertEquals(FlowTerminal.FAILED, fail.terminal());
        assertEquals("RTS-RES-002", fail.errorCode());
        assertNull(fail.item());
        assertEquals(0, fail.amount());

        FlowObservation unknownPlayer = new FlowObservation(20L, List.of(FlowTestSupport.chest(FlowTestSupport.IRON, 20)),
                FlowTestSupport.snapshot(FlowTestSupport.PLAYER, Source.PLAYER_INVENTORY, Confidence.UNKNOWN,
                        List.of()), Set.of());
        assertEquals(FlowTerminal.FAILED, planner.next(strict, INITIAL, unknownPlayer).terminal(),
                "unknown player inventory is not an empty-but-usable destination");

        FlowObservation unavailableSource = new FlowObservation(20L, List.of(), FlowTestSupport.player(
                FlowTestSupport.IRON, 0), Set.of(FlowTestSupport.CHEST));
        assertEquals(FlowTerminal.FAILED, planner.next(strict, INITIAL, unavailableSource).terminal());
    }

    @Test
    void fetchVirtualSourceNeedsConfirmedEvidenceWhileContainerMayBeObserved() {
        FlowRequest request = FlowTestSupport.request(FlowKind.FETCH, List.of(ResourceAmount.items(FlowTestSupport.IRON, 8)),
                List.of(), List.of(FlowTestSupport.CHEST), null, List.of());
        for (Source source : List.of(Source.AE2_TERMINAL, Source.LP_REQUEST_TABLE)) {
            FlowObservation observed = FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 0),
                    FlowTestSupport.snapshot(FlowTestSupport.CHEST, source, Confidence.OBSERVED,
                            List.of(FlowTestSupport.entry(FlowTestSupport.CHEST, 0, FlowTestSupport.IRON, 20, 64))));
            assertEquals(FlowTerminal.FAILED, planner.next(request, INITIAL, observed).terminal(),
                    source.name() + ": AE2/LP preview/observed is not stable execution evidence");
            FlowObservation confirmed = FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 0),
                    FlowTestSupport.snapshot(FlowTestSupport.CHEST, source, Confidence.CONFIRMED,
                            List.of(FlowTestSupport.entry(FlowTestSupport.CHEST, 0, FlowTestSupport.IRON, 20, 64))));
            FlowDecision move = planner.next(request, INITIAL, confirmed);
            assertEquals(FlowDecision.Kind.MOVE, move.kind());
            assertEquals(8, move.amount());
        }
        FlowObservation observedChest = FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 0),
                FlowTestSupport.snapshot(FlowTestSupport.CHEST, Source.CONTAINER, Confidence.OBSERVED,
                        List.of(FlowTestSupport.entry(FlowTestSupport.CHEST, 0, FlowTestSupport.IRON, 20, 64))));
        assertEquals(FlowDecision.Kind.MOVE, planner.next(request, INITIAL, observedChest).kind());
    }

    @Test
    void depositNeedsPhysicalTargetAndMovesOnlyAvailablePlayerStockUnderPartialPolicy() {
        FlowRequest request = FlowTestSupport.request(FlowKind.DEPOSIT, List.of(ResourceAmount.items(FlowTestSupport.IRON, 12)),
                List.of(), List.of(), FlowTestSupport.CHEST, List.of());
        FlowDecision move = planner.next(request, INITIAL,
                FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 20),
                        FlowTestSupport.chest(FlowTestSupport.IRON, 0)));
        assertEquals(FlowDecision.Kind.MOVE, move.kind());
        assertEquals(FlowTestSupport.PLAYER, move.from());
        assertEquals(FlowTestSupport.CHEST, move.to());
        assertEquals(12, move.amount());

        FlowState confirmed = stateWith(FlowTestSupport.IRON.canonical(), 12);
        FlowDecision done = planner.next(request, confirmed,
                FlowTestSupport.observation(21L, FlowTestSupport.player(FlowTestSupport.IRON, 8),
                        FlowTestSupport.chest(FlowTestSupport.IRON, 12)));
        assertEquals(FlowTerminal.COMPLETED, done.terminal());

        FlowDecision partial = planner.next(request, INITIAL,
                FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 5),
                        FlowTestSupport.chest(FlowTestSupport.IRON, 0)));
        assertEquals(FlowDecision.Kind.MOVE, partial.kind());
        assertEquals(5, partial.amount(), "deposit defaults to allowPartial for player stock");

        FlowConstraints strict = new FlowConstraints(false, false, false, true, false, 8, 10);
        FlowRequest strictRequest = new FlowRequest("strict", FlowKind.DEPOSIT,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 12)), List.of(), List.of(), FlowTestSupport.CHEST,
                List.of(), List.of(), strict);
        FlowDecision refused = planner.next(strictRequest, INITIAL,
                FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 5),
                        FlowTestSupport.chest(FlowTestSupport.IRON, 0)));
        assertEquals(FlowTerminal.FAILED, refused.terminal());
        assertEquals("RTS-RES-002", refused.errorCode());
        assertEquals(0, refused.amount());
    }

    @Test
    void depositRejectsMissingUnknownOrVirtualTargetsWithoutSelectingAnotherStorage() {
        FlowRequest noTarget = FlowTestSupport.request(FlowKind.DEPOSIT, List.of(ResourceAmount.items(FlowTestSupport.IRON, 1)),
                List.of(), List.of(FlowTestSupport.CHEST), null, List.of());
        FlowDecision missing = planner.next(noTarget, INITIAL,
                FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 10),
                        FlowTestSupport.chest(FlowTestSupport.IRON, 0)));
        assertEquals(FlowTerminal.FAILED, missing.terminal());
        assertEquals("RTS-INT-016", missing.errorCode());
        assertNull(missing.to());

        FlowRequest request = FlowTestSupport.request(FlowKind.DEPOSIT, List.of(ResourceAmount.items(FlowTestSupport.IRON, 1)),
                List.of(), List.of(), FlowTestSupport.CHEST, List.of());
        for (Source source : List.of(Source.AE2_TERMINAL, Source.LP_REQUEST_TABLE, Source.PLAYER_INVENTORY)) {
            FlowObservation virtualTarget = FlowTestSupport.observation(20L,
                    FlowTestSupport.player(FlowTestSupport.IRON, 10),
                    FlowTestSupport.snapshot(FlowTestSupport.CHEST, source, Confidence.CONFIRMED,
                            List.of(FlowTestSupport.entry(FlowTestSupport.CHEST, 0, FlowTestSupport.IRON, 0, 64))));
            FlowDecision refused = planner.next(request, INITIAL, virtualTarget);
            assertEquals(FlowTerminal.FAILED, refused.terminal(), source.name());
            assertEquals("RTS-INT-016", refused.errorCode(), source.name());
        }
        FlowObservation unknownTarget = FlowTestSupport.observation(20L,
                FlowTestSupport.player(FlowTestSupport.IRON, 10),
                FlowTestSupport.snapshot(FlowTestSupport.CHEST, Source.CONTAINER, Confidence.UNKNOWN,
                        List.of(FlowTestSupport.entry(FlowTestSupport.CHEST, 0, FlowTestSupport.IRON, 0, 64))));
        FlowDecision unknown = planner.next(request, INITIAL, unknownTarget);
        assertEquals(FlowTerminal.FAILED, unknown.terminal());
        assertEquals("RTS-RES-003", unknown.errorCode());
        assertEquals(FlowTerminal.UNCERTAIN, planner.next(request,
                new FlowState(0, Map.of(), Map.of(), List.of(), List.of(), false, true, "RTS-RES-017"),
                unknownTarget).terminal());
    }
}
