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
import org.junit.jupiter.api.Test;

/** P043 pure SURPLUS rules: amount minus keep, physical target, partial residual and UNKNOWN. */
final class SurplusPlanTest {
    private final StorageFlowPlanner planner = new StorageFlowPlanner();
    private static final FlowState INITIAL = FlowState.initial();
    private static final StorageId CHEST2 = new StorageId("v1/s/CHEST/0/9/64/9");

    private static FlowState confirmed(long amount) {
        return new FlowState(0, Map.of(FlowTestSupport.IRON.canonical(), amount), Map.of(), List.of(), List.of("r1"),
                true, false, "");
    }

    @Test
    void surplusMovesExactHeldAmountAboveKeepAndLeavesKeepUntouched() {
        FlowRequest request = new FlowRequest("surplus-iron", FlowKind.SURPLUS,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 20)), List.of(8L), List.of(),
                FlowTestSupport.CHEST, List.of(), List.of(), FlowConstraints.defaults(FlowKind.SURPLUS));
        FlowObservation obs = FlowTestSupport.observation(20L,
                FlowTestSupport.player(FlowTestSupport.IRON, 20), FlowTestSupport.chest(FlowTestSupport.IRON, 0));
        FlowDecision move = planner.next(request, INITIAL, obs);
        assertEquals(FlowDecision.Kind.MOVE, move.kind());
        assertEquals(FlowTestSupport.PLAYER, move.from());
        assertEquals(FlowTestSupport.CHEST, move.to());
        assertEquals(12, move.amount(), "20 held - 8 keep = 12 surplus");
        FlowDecision done = planner.next(request, confirmed(12),
                FlowTestSupport.observation(21L, FlowTestSupport.player(FlowTestSupport.IRON, 8),
                        FlowTestSupport.chest(FlowTestSupport.IRON, 12)));
        assertEquals(FlowTerminal.COMPLETED, done.terminal());
        assertEquals("", done.errorCode());
        assertNull(done.from());
    }

    @Test
    void keepAtOrAboveHeldAmountIsImmediatelyCompletedWithNoMoveOrTarget() {
        FlowRequest request = new FlowRequest("surplus-zero", FlowKind.SURPLUS,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 8)), List.of(8L), List.of(), null, List.of(),
                List.of(), FlowConstraints.defaults(FlowKind.SURPLUS));
        FlowDecision done = planner.next(request, INITIAL,
                FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 8)));
        assertEquals(FlowDecision.Kind.DONE, done.kind());
        assertEquals(FlowTerminal.COMPLETED, done.terminal());
        assertEquals(0, done.amount());
        assertNull(done.to());
        FlowDecision noStock = planner.next(request, INITIAL,
                FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 0)));
        assertEquals(FlowTerminal.COMPLETED, noStock.terminal(), "no surplus is left to move");
    }

    @Test
    void partialSurplusStopsAtAvailableMovableStockAndPreservesUnmovedResidual() {
        FlowRequest request = new FlowRequest("surplus-short", FlowKind.SURPLUS,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 20)), List.of(8L), List.of(),
                FlowTestSupport.CHEST, List.of(), List.of(), FlowConstraints.defaults(FlowKind.SURPLUS));
        FlowObservation obs = FlowTestSupport.observation(20L,
                FlowTestSupport.player(FlowTestSupport.IRON, 10), FlowTestSupport.chest(FlowTestSupport.IRON, 0));
        FlowDecision move = planner.next(request, INITIAL, obs);
        assertEquals(FlowDecision.Kind.MOVE, move.kind());
        assertEquals(2, move.amount(), "only held amount above keep is movable");
        FlowObservation after = FlowTestSupport.observation(21L, FlowTestSupport.player(FlowTestSupport.IRON, 8),
                FlowTestSupport.chest(FlowTestSupport.IRON, 2));
        FlowState partialState = new FlowState(0, Map.of(FlowTestSupport.IRON.canonical(), 2L),
                Map.of(FlowTestSupport.IRON.canonical(), 0L), List.of(), List.of("r1"), true, false, "");
        FlowDecision partial = planner.next(request, partialState, after);
        assertEquals(FlowTerminal.PARTIAL, partial.terminal());
        assertEquals("RTS-RES-016", partial.errorCode());
        assertEquals(0, partial.amount());

        FlowConstraints strict = new FlowConstraints(false, false, false, true, false, 8, 10);
        FlowRequest strictRequest = new FlowRequest("surplus-strict", FlowKind.SURPLUS,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 20)), List.of(8L), List.of(),
                FlowTestSupport.CHEST, List.of(), List.of(), strict);
        FlowDecision zero = planner.next(strictRequest, INITIAL, obs);
        assertEquals(FlowTerminal.FAILED, zero.terminal());
        assertEquals("RTS-RES-016", zero.errorCode());
        assertEquals(0, zero.amount());
    }

    @Test
    void surplusNeedsPhysicalDestinationAndTakesExplicitTargetOrRecordedStashStorage() {
        FlowRequest noTarget = new FlowRequest("surplus-no-target", FlowKind.SURPLUS,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 12)), List.of(4L), List.of(), null, List.of(),
                List.of(), FlowConstraints.defaults(FlowKind.SURPLUS));
        FlowObservation obs = FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 12),
                FlowTestSupport.chest(FlowTestSupport.IRON, 0));
        FlowDecision failed = planner.next(noTarget, INITIAL, obs);
        assertEquals(FlowTerminal.FAILED, failed.terminal());
        assertEquals("RTS-RES-016", failed.errorCode());
        assertNull(failed.to());

        StashRecord recorded = new StashRecord("s1", CHEST2, FlowTestSupport.IRON, 5, 0, 10L);
        FlowRequest withStash = new FlowRequest("surplus-stash-target", FlowKind.SURPLUS,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 12)), List.of(4L), List.of(), null,
                List.of(recorded), List.of(), FlowConstraints.defaults(FlowKind.SURPLUS));
        FlowDecision move = planner.next(withStash, INITIAL,
                FlowTestSupport.observation(20L, FlowTestSupport.player(FlowTestSupport.IRON, 12),
                        FlowTestSupport.snapshot(CHEST2, Source.CONTAINER, Confidence.CONFIRMED,
                                List.of(FlowTestSupport.entry(CHEST2, 0, FlowTestSupport.IRON, 0, 64)))));
        assertEquals(FlowDecision.Kind.MOVE, move.kind());
        assertEquals(CHEST2, move.to());
        assertEquals(8, move.amount());

        FlowObservation virtualTarget = FlowTestSupport.observation(20L,
                FlowTestSupport.player(FlowTestSupport.IRON, 12),
                FlowTestSupport.snapshot(FlowTestSupport.CHEST, Source.AE2_TERMINAL, Confidence.CONFIRMED,
                        List.of(FlowTestSupport.entry(FlowTestSupport.CHEST, 0, FlowTestSupport.IRON, 0, 64))));
        FlowRequest explicit = new FlowRequest("surplus-virtual", FlowKind.SURPLUS,
                List.of(ResourceAmount.items(FlowTestSupport.IRON, 12)), List.of(4L), List.of(),
                FlowTestSupport.CHEST, List.of(), List.of(), FlowConstraints.defaults(FlowKind.SURPLUS));
        FlowDecision refused = planner.next(explicit, INITIAL, virtualTarget);
        assertEquals(FlowTerminal.FAILED, refused.terminal(), "virtual AE2 storage is never a surplus target");
        assertEquals("RTS-RES-016", refused.errorCode());
    }

    @Test
    void surplusFluidUsesMillibucketKeepAndUnknownStateIsUncertainNotSuccess() {
        FlowRequest fluid = new FlowRequest("surplus-fluid", FlowKind.SURPLUS,
                List.of(ResourceAmount.fluid(FlowTestSupport.WATER, 9000)), List.of(2000L), List.of(),
                FlowTestSupport.TANK, List.of(), List.of(), FlowConstraints.defaults(FlowKind.SURPLUS));
        FlowObservation obs = FlowTestSupport.observation(30L,
                FlowTestSupport.player(FlowTestSupport.WATER, 9000), FlowTestSupport.tank(FlowTestSupport.WATER, 0));
        FlowDecision move = planner.next(fluid, INITIAL, obs);
        assertEquals(FlowDecision.Kind.MOVE, move.kind());
        assertEquals(FlowTestSupport.WATER, move.item());
        assertEquals(7000, move.amount(), "fluid keep is in mB");
        assertEquals(FlowTestSupport.TANK, move.to());
        FlowState unknown = new FlowState(0, Map.of(), Map.of(), List.of(), List.of("r1"), true, true,
                "RTS-RES-017");
        FlowDecision uncertain = planner.next(fluid, unknown, obs);
        assertEquals(FlowTerminal.UNCERTAIN, uncertain.terminal());
        assertEquals("RTS-RES-017", uncertain.errorCode());
        FlowObservation unknownPlayer = new FlowObservation(30L, List.of(), FlowTestSupport.snapshot(
                FlowTestSupport.PLAYER, Source.PLAYER_INVENTORY, Confidence.UNKNOWN, List.of()), java.util.Set.of());
        assertEquals(FlowTerminal.FAILED, planner.next(fluid, INITIAL, unknownPlayer).terminal());
    }
}
