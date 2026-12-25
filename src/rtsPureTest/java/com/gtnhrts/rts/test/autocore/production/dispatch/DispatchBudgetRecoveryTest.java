package com.gtnhrts.rts.test.autocore.production.dispatch;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.PortKind;
import com.gtnhrts.rts.api.machine.PortRef;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.ClaimKind;
import com.gtnhrts.rts.api.plan.ClaimState;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchBudget;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchPolicy;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchRequest;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchResult;
import com.gtnhrts.rts.autocore.production.dispatch.NoAssignment;
import com.gtnhrts.rts.autocore.production.dispatch.SiteDispatcher;
import com.gtnhrts.rts.autocore.production.dispatch.StageRequirements;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P078 boundaries 8-10/12: no hard pick, budgets/cancel, changed snapshots and immutable evidence. */
final class DispatchBudgetRecoveryTest {
    private final SiteDispatcher dispatcher = new SiteDispatcher();
    private final WorldPos reference = new WorldPos(0, new BlockPos(0, 64, 0));

    @Test
    void exhaustedCandidateOrPortBudgetReturnsBudgetNeverNoCandidateOrPartialAssignment() {
        Station a = DispatchFixtures.station("a", 0, "mach", 1, Set.of());
        Station b = DispatchFixtures.station("b", 1, "mach", 1, Set.of());
        PlanStage stage = DispatchFixtures.stage(2, Set.of());
        DispatchBudget candidateBudget = new DispatchBudget(1, 64, 32);
        DispatchPolicy candidatePolicy = DispatchFixtures.policy(1, Integer.MAX_VALUE, candidateBudget, true, false,
                true, false);
        DispatchResult candidateResult = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(a, b),
                DispatchFixtures.topology(List.of()), List.of(), candidatePolicy, StageRequirements.none(), reference,
                0L));
        assertFalse(candidateResult.assigned());
        assertEquals("BUDGET", candidateResult.waitingReason());
        assertTrue(candidateResult.deviations().isEmpty());
        assertEquals("BUDGET", candidateResult.noAssignment().orElseThrow().waitingReason());
        assertTrue(candidateResult.diagnostics().stream().anyMatch(d -> d.messageKey().equals("rts.automation.dispatch.diag.budget")));

        Station portA = DispatchFixtures.station("pa", 0, "mach", 1, Set.of("p1"));
        Station portB = DispatchFixtures.station("pb", 1, "mach", 1, Set.of("p1"));
        PortRef ref = DispatchFixtures.port("p1", PortKind.ITEM_IN, Set.of("pa", "pb"), Set.of());
        DispatchBudget portBudget = new DispatchBudget(64, 1, 32);
        DispatchPolicy portPolicy = DispatchFixtures.policy(1, Integer.MAX_VALUE, portBudget, true, false, true, false);
        DispatchResult portResult = dispatcher.dispatch(DispatchFixtures.request(
                DispatchFixtures.stage(2, Set.of("p1")), List.of(portA, portB), DispatchFixtures.topology(List.of(ref)),
                List.of(), portPolicy, StageRequirements.none(), reference, 0L));
        assertFalse(portResult.assigned(), "budget exhaustion must not be consumed as a partial/no-candidate result");
        assertEquals("BUDGET", portResult.waitingReason());
        assertTrue(portResult.deviations().isEmpty());
    }

    @Test
    void cancelledDispatchReturnsCancelledWithNoAssignmentsDeviationsOrMutation() {
        Station station = DispatchFixtures.station("s1", 0, "mach", 1, Set.of());
        Station other = DispatchFixtures.station("s2", 1, "mach", 1, Set.of());
        PlanStage stage = DispatchFixtures.stage(3, Set.of(), java.util.Optional.of("s1"), Set.of());
        List<Station> stations = new ArrayList<>(List.of(station, other));
        CancelToken cancelled = () -> true;
        DispatchRequest request = DispatchFixtures.request(stage, stations, DispatchFixtures.topology(List.of()),
                List.of(), DispatchFixtures.policy(2), cancelled, StageRequirements.none(), reference, 9L, null);
        DispatchResult result = dispatcher.dispatch(request);
        assertFalse(result.assigned());
        assertEquals("CANCELLED", result.waitingReason());
        assertTrue(result.deviations().isEmpty());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().equals("rts.automation.dispatch.diag.cancelled")));
        assertEquals(3, stage.batches());
        assertEquals(List.of(station, other), stations, "dispatch never mutates the caller's station list");
        assertFalse(result.noAssignment().orElseThrow().replan());
    }

    @Test
    void noCandidateOutcomesAreExplicitWaitingOrReplanNotHardPick() {
        PlanStage stage = DispatchFixtures.stage(1, Set.of());
        DispatchResult empty = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1)));
        assertFalse(empty.assigned());
        assertEquals("BLOCKED", empty.waitingReason());
        assertTrue(empty.noAssignment().orElseThrow().replan());

        Station active = DispatchFixtures.stationAt("busy", 0, 0, "mach", 1, 0, true, Set.of(1), Evidence.CONFIRMED,
                TriState.YES, TriState.YES, true, Set.of());
        DispatchResult occupied = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(active),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1)));
        assertEquals("WAIT_OCCUPIED", occupied.waitingReason());
        assertFalse(occupied.noAssignment().orElseThrow().replan());

        Station noPower = DispatchFixtures.stationAt("unpowered", 0, 0, "mach", 1, 0, true, Set.of(1),
                Evidence.CONFIRMED, TriState.YES, TriState.YES, false, false, Set.of());
        DispatchResult replan = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(noPower),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1)));
        assertEquals("NEED_REPLAN", replan.waitingReason());
        assertTrue(replan.noAssignment().orElseThrow().replan());

        Station withPort = DispatchFixtures.station("port-station", 0, "mach", 1, Set.of("p1"));
        PortRef occupiedPort = DispatchFixtures.port("p1", PortKind.ITEM_IN, Set.of("port-station"), Set.of("holder"));
        DispatchResult waitingPort = dispatcher.dispatch(DispatchFixtures.request(DispatchFixtures.stage(1, Set.of("p1")),
                List.of(withPort), DispatchFixtures.topology(List.of(occupiedPort)), List.of(),
                DispatchFixtures.policy(1)));
        assertEquals("WAIT_PORT", waitingPort.waitingReason());
        assertFalse(waitingPort.noAssignment().orElseThrow().replan());
        assertThrows(IllegalArgumentException.class, () -> new NoAssignment("UNKNOWN_REASON", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new DispatchResult(List.of(), "UNKNOWN_REASON", List.of(), List.of()));
    }

    @Test
    void changedSnapshotInvalidatesPriorAdviceAndSameDispatcherHasNoStaleAssignmentCache() {
        Station first = DispatchFixtures.station("s1", 0, "mach", 1, Set.of());
        Station second = DispatchFixtures.station("s2", 1, "mach", 1, Set.of());
        PlanStage stage = DispatchFixtures.stage(2, Set.of());
        DispatchPolicy oneAtATime = DispatchFixtures.policy(1, Integer.MAX_VALUE, DispatchBudget.standard(), true, false,
                true, false);
        DispatchRequest before = DispatchFixtures.request(stage, List.of(first, second), DispatchFixtures.topology(List.of()),
                List.of(), oneAtATime, StageRequirements.none(), reference, 1L);
        DispatchResult old = dispatcher.dispatch(before);
        assertEquals("s1", old.assignments().get(0).station().id().value());
        DispatchResult oldAgain = dispatcher.dispatch(before);
        assertEquals(old, oldAgain);

        Station firstNowActive = DispatchFixtures.stationAt("s1", 0, 0, "mach", 1, 0, true, Set.of(1),
                Evidence.CONFIRMED, TriState.YES, TriState.YES, true, Set.of());
        DispatchResult after = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(firstNowActive, second),
                DispatchFixtures.topology(List.of()), List.of(), oneAtATime, StageRequirements.none(), reference, 2L));
        assertEquals("s2", after.assignments().get(0).station().id().value(), "new snapshot must be re-evaluated");
        assertTrue(after.assignments().get(0).deviation().isEmpty(), "no preferred station means no deviation");
        assertEquals("s1", old.assignments().get(0).station().id().value(), "old result remains an immutable historical value");

        // A new active claim on s2's required port also invalidates the old choice.
        Station s2 = DispatchFixtures.station("s2port", 1, "mach", 1, Set.of("p9"));
        PortRef p9 = DispatchFixtures.port("p9", PortKind.ITEM_IN, Set.of("s2port"), Set.of());
        PlanStage ported = DispatchFixtures.stage(2, Set.of("p9"));
        DispatchRequest beforeClaim = DispatchFixtures.request(ported, List.of(s2), DispatchFixtures.topology(List.of(p9)),
                List.of(), oneAtATime);
        assertTrue(dispatcher.dispatch(beforeClaim).assigned());
        PortClaim held = new PortClaim("c9", "other", 0, "g9", Set.of("p9"), ClaimKind.LOAD, ClaimState.HELD, 0L);
        DispatchResult afterClaim = dispatcher.dispatch(DispatchFixtures.request(ported, List.of(s2),
                DispatchFixtures.topology(List.of(p9)), List.of(held), oneAtATime));
        assertFalse(afterClaim.assigned());
        assertEquals("WAIT_PORT", afterClaim.waitingReason());
    }

    @Test
    void valueObjectsCopyInputsAndRejectInvalidPolicyBudgetAndResultShapes() {
        List<Station> stations = new ArrayList<>(List.of(DispatchFixtures.station("s1", 0, "mach", 1, Set.of())));
        DispatchRequest request = DispatchFixtures.request(DispatchFixtures.stage(1, Set.of()), stations,
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1));
        stations.clear();
        assertEquals(1, request.stations().size(), "request keeps a defensive station snapshot");
        assertTrue(dispatcher.dispatch(request).assigned());
        assertThrows(UnsupportedOperationException.class, () -> request.stations().clear());
        assertThrows(IllegalArgumentException.class, () -> new DispatchBudget(0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new DispatchPolicy(true, true, true, 0, true,
                DispatchBudget.standard()));
        assertThrows(IllegalArgumentException.class, () -> new DispatchPolicy(true, true, true, 33, true,
                DispatchBudget.standard()));
        assertThrows(IllegalArgumentException.class, () -> new DispatchPolicy(true, true, true, 1, true,
                DispatchBudget.standard(), false, 0));
        assertThrows(IllegalArgumentException.class, () -> new StageRequirements(" ", null, 0, 0, false, null, true));
        assertThrows(IllegalArgumentException.class, () -> new StageRequirements(null, null, -1, 0, false, null, true));
        assertThrows(IllegalArgumentException.class, () -> new StageRequirements(null, null, 0, 0, false, 0, true));
        assertFalse(StageRequirements.none().hasCapabilityPredicate());
    }
}
