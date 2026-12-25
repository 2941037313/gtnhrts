package com.gtnhrts.rts.test.autocore.production.dispatch;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.PortRef;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.ClaimState;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.autocore.production.dispatch.Assignment;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchBudget;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchPolicy;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchRequest;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchResult;
import com.gtnhrts.rts.autocore.production.dispatch.NoAssignment;
import com.gtnhrts.rts.autocore.production.dispatch.SiteDispatcher;
import com.gtnhrts.rts.autocore.production.dispatch.StageRequirements;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P078 boundaries 1-3/11-12: preference/bound, capability filtering, unknown and stable ordering. */
final class SiteDispatcherTest {
    private final SiteDispatcher dispatcher = new SiteDispatcher();
    private final WorldPos reference = new WorldPos(0, new BlockPos(0, 64, 0));

    @Test
    void preferredWinsOverCloserAndTiesUseDistanceSpeedThenStationId() {
        Station near = DispatchFixtures.station("s-near", 1, "mach", 1, Set.of());
        Station far = DispatchFixtures.station("s-far", 10, "mach", 5, Set.of());
        PlanStage preferred = DispatchFixtures.stage(3, Set.of(), Optional.of("s-far"), Set.of());
        DispatchRequest request = DispatchFixtures.request(preferred, List.of(near, far), DispatchFixtures.topology(List.of()),
                List.of(), DispatchFixtures.policy(1), StageRequirements.none(), reference, 0L);
        DispatchResult preferredResult = dispatcher.dispatch(request);
        assertTrue(preferredResult.assigned());
        Assignment first = preferredResult.assignments().get(0);
        assertEquals("s-far", first.station().id().value(), "preference ranks above distance/speed");
        assertEquals(3, first.batchCount());
        assertEquals("PREFERRED", first.reason());
        assertTrue(first.deviation().isEmpty());
        assertTrue(preferredResult.deviations().isEmpty());
        assertTrue(preferredResult.diagnostics().isEmpty());
        assertTrue(first.ports().isEmpty());
        assertEquals("", preferredResult.waitingReason());

        PlanStage noPreference = DispatchFixtures.stage(3, Set.of());
        DispatchResult byDistance = dispatcher.dispatch(DispatchFixtures.request(noPreference, List.of(far, near),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1), StageRequirements.none(),
                reference, 0L));
        assertEquals("s-near", byDistance.assignments().get(0).station().id().value());
        assertEquals("ALTERNATE", byDistance.assignments().get(0).reason());

        DispatchPolicy speedOnly = DispatchFixtures.policy(1, Integer.MAX_VALUE, DispatchBudget.standard(), true, false,
                false, true);
        DispatchResult bySpeed = dispatcher.dispatch(DispatchFixtures.request(noPreference, List.of(near, far),
                DispatchFixtures.topology(List.of()), List.of(), speedOnly, StageRequirements.none(), reference, 0L));
        assertEquals("s-far", bySpeed.assignments().get(0).station().id().value(), "higher speed tier wins when distance is off");

        Station tiedZ = DispatchFixtures.station("s-z", 5, "mach", 1, Set.of());
        Station tiedA = DispatchFixtures.station("s-a", 5, "mach", 1, Set.of());
        DispatchResult tie = dispatcher.dispatch(DispatchFixtures.request(noPreference, List.of(tiedZ, tiedA),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1), StageRequirements.none(),
                reference, 0L));
        assertEquals("s-a", tie.assignments().get(0).station().id().value(), "stationId is the final stable tie-break");
        DispatchResult tieReordered = dispatcher.dispatch(DispatchFixtures.request(noPreference, List.of(tiedA, tiedZ),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1), StageRequirements.none(),
                reference, 0L));
        assertEquals(tie, tieReordered, "input station order must not change the result");
    }

    @Test
    void preferredUnavailableFallsBackAndRecordsPlanDeviationEvidence() {
        Station preferred = DispatchFixtures.stationAt("s-pref", 0, 0, "mach", 2, 0, true, Set.of(1),
                Evidence.CONFIRMED, TriState.YES, TriState.YES, true, Set.of());
        Station ok = DispatchFixtures.station("s-ok", 1, "mach", 2, Set.of());
        PlanStage stage = DispatchFixtures.stage(2, Set.of(), Optional.of("s-pref"), Set.of());
        DispatchPolicy policy = DispatchFixtures.policy(1, Integer.MAX_VALUE, DispatchBudget.standard(), true, false,
                true, false);
        DispatchResult result = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(preferred, ok),
                DispatchFixtures.topology(List.of()), List.of(), policy, StageRequirements.none(), reference, 7L));
        assertTrue(result.assigned());
        Assignment assignment = result.assignments().get(0);
        assertEquals("s-ok", assignment.station().id().value());
        assertEquals("SUBSTITUTE", assignment.reason());
        assertEquals(2, assignment.batchCount());
        assertTrue(assignment.deviation().isPresent());
        assertEquals("s-pref", assignment.deviation().get().fromStation());
        assertEquals("s-ok", assignment.deviation().get().toStation());
        assertEquals("OCCUPIED", assignment.deviation().get().reasonCode());
        assertEquals(7L, assignment.deviation().get().tick());
        assertEquals(List.of(assignment.deviation().get()), result.deviations());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().equals("rts.automation.dispatch.diag.occupied")));
    }

    @Test
    void boundStationIsNeverSubstitutedAndUnavailableSubstitutesCanBeDisabled() {
        Station boundBusy = DispatchFixtures.stationAt("s-bind", 0, 0, "mach", 2, 0, true, Set.of(1),
                Evidence.CONFIRMED, TriState.YES, TriState.YES, true, Set.of());
        Station other = DispatchFixtures.station("s-other", 1, "mach", 2, Set.of());
        PlanStage bound = DispatchFixtures.stage(3, Set.of(), Optional.of("s-bind"), Set.of(StageFlag.BOUND_STATION));
        DispatchResult boundResult = dispatcher.dispatch(DispatchFixtures.request(bound, List.of(boundBusy, other),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(2), StageRequirements.none(),
                reference, 0L));
        assertFalse(boundResult.assigned());
        assertEquals("WAIT_OCCUPIED", boundResult.waitingReason());
        assertTrue(boundResult.deviations().isEmpty());
        assertEquals("WAIT_OCCUPIED", boundResult.noAssignment().orElseThrow().waitingReason());
        assertTrue(boundResult.noAssignment().orElseThrow().replan() == false);

        Station boundMissing = DispatchFixtures.station("s-present", 1, "mach", 2, Set.of());
        PlanStage boundAbsent = DispatchFixtures.stage(1, Set.of(), Optional.of("s-absent"),
                Set.of(StageFlag.BOUND_STATION));
        DispatchResult blocked = dispatcher.dispatch(DispatchFixtures.request(boundAbsent, List.of(boundMissing),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(2), StageRequirements.none(),
                reference, 0L));
        assertFalse(blocked.assigned());
        assertEquals("NEED_REPLAN", blocked.waitingReason());

        PlanStage boundGood = DispatchFixtures.stage(2, Set.of(), Optional.of("s-other"),
                Set.of(StageFlag.BOUND_STATION));
        DispatchResult boundAssigned = dispatcher.dispatch(DispatchFixtures.request(boundGood, List.of(boundGoodStation()),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1), StageRequirements.none(),
                reference, 0L));
        assertTrue(boundAssigned.assigned());
        assertEquals("BOUND_STATION", boundAssigned.assignments().get(0).reason());
        assertTrue(boundAssigned.deviations().isEmpty());

        Station preferredBusy = DispatchFixtures.stationAt("s-pref", 0, 0, "mach", 2, 0, true, Set.of(1),
                Evidence.CONFIRMED, TriState.YES, TriState.YES, true, Set.of());
        PlanStage noSub = DispatchFixtures.stage(1, Set.of(), Optional.of("s-pref"), Set.of());
        DispatchPolicy policyNoSub = DispatchFixtures.policy(1, Integer.MAX_VALUE, DispatchBudget.standard(), false,
                false, true, false);
        DispatchResult noSubResult = dispatcher.dispatch(DispatchFixtures.request(noSub,
                List.of(preferredBusy, DispatchFixtures.station("s-fallback", 2, "mach", 2, Set.of())),
                DispatchFixtures.topology(List.of()), List.of(), policyNoSub, StageRequirements.none(), reference, 0L));
        assertFalse(noSubResult.assigned());
        assertEquals("WAIT_OCCUPIED", noSubResult.waitingReason());
        DispatchResult noPreferred = dispatcher.dispatch(DispatchFixtures.request(
                DispatchFixtures.stage(1, Set.of()), List.of(other), DispatchFixtures.topology(List.of()), List.of(),
                policyNoSub, StageRequirements.none(), reference, 0L));
        assertEquals("NEED_REPLAN", noPreferred.waitingReason());
    }

    private static Station boundGoodStation() {
        return DispatchFixtures.station("s-other", 1, "mach", 2, Set.of());
    }

    @Test
    void unknownAndUnverifiedStationsAreExcludedUnlessPolicyExplicitlyAllowsUnverifiedOnly() {
        PlanStage stage = DispatchFixtures.stage(1, Set.of());
        Station unknown = DispatchFixtures.stationAt("s-unknown", 0, 0, "mach", 2, 0, true, Set.of(1), Evidence.UNKNOWN,
                TriState.YES, TriState.YES, false, Set.of());
        DispatchResult unknownResult = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(unknown),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1), StageRequirements.none(),
                reference, 0L));
        assertFalse(unknownResult.assigned());
        assertEquals("NEED_REPLAN", unknownResult.waitingReason());
        assertTrue(unknownResult.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".unknown")));

        Station unverified = DispatchFixtures.stationAt("s-unverified", 0, 0, "mach", 2, 0, true, Set.of(1),
                Evidence.UNVERIFIED, TriState.YES, TriState.YES, false, Set.of());
        DispatchResult defaultPolicy = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(unverified),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1), StageRequirements.none(),
                reference, 0L));
        assertFalse(defaultPolicy.assigned());
        DispatchPolicy allowUnverified = DispatchFixtures.policy(1, Integer.MAX_VALUE, DispatchBudget.standard(), true,
                true, true, false);
        DispatchResult allowed = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(unverified),
                DispatchFixtures.topology(List.of()), List.of(), allowUnverified, StageRequirements.none(), reference, 0L));
        assertTrue(allowed.assigned(), "explicit policy may select UNVERIFIED and driver must recheck before execution");
        DispatchResult stillUnknown = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(unknown),
                DispatchFixtures.topology(List.of()), List.of(), allowUnverified, StageRequirements.none(), reference, 0L));
        assertFalse(stillUnknown.assigned(), "UNKNOWN is never selected even with the unverified opt-in");
    }

    @Test
    void capabilityStructureMaintenanceAndPowerRequirementsFilterStations() {
        StageRequirements need = new StageRequirements("mach", null, 2, 400, true, 2, true);
        Station good = DispatchFixtures.stationAt("good", 0, 2, "mach", 3, 500, true, Set.of(1, 2),
                Evidence.CONFIRMED, TriState.YES, TriState.YES, false, true, Set.of());
        List<Station> rejected = List.of(
                DispatchFixtures.stationAt("wrong-group", 0, 2, "other", 3, 500, true, Set.of(1, 2), Evidence.CONFIRMED,
                        TriState.YES, TriState.YES, false, true, Set.of()),
                DispatchFixtures.stationAt("low-tier", 0, 2, "mach", 1, 500, true, Set.of(1, 2), Evidence.CONFIRMED,
                        TriState.YES, TriState.YES, false, true, Set.of()),
                DispatchFixtures.stationAt("low-heat", 0, 2, "mach", 3, 100, true, Set.of(1, 2), Evidence.CONFIRMED,
                        TriState.YES, TriState.YES, false, true, Set.of()),
                DispatchFixtures.stationAt("dirty", 0, 2, "mach", 3, 500, false, Set.of(1, 2), Evidence.CONFIRMED,
                        TriState.YES, TriState.YES, false, true, Set.of()),
                DispatchFixtures.stationAt("no-circuit", 0, 2, "mach", 3, 500, true, Set.of(1), Evidence.CONFIRMED,
                        TriState.YES, TriState.YES, false, true, Set.of()),
                DispatchFixtures.stationAt("unpowered", 0, 2, "mach", 3, 500, true, Set.of(1, 2), Evidence.CONFIRMED,
                        TriState.YES, TriState.YES, false, false, Set.of()),
                DispatchFixtures.stationAt("bad-structure", 0, 2, "mach", 3, 500, true, Set.of(1, 2), Evidence.CONFIRMED,
                        TriState.NO, TriState.YES, false, true, Set.of()),
                DispatchFixtures.stationAt("bad-maintenance", 0, 2, "mach", 3, 500, true, Set.of(1, 2), Evidence.CONFIRMED,
                        TriState.YES, TriState.NO, false, true, Set.of()));
        PlanStage stage = DispatchFixtures.stage(2, Set.of());
        DispatchResult goodResult = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(good),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1), need, reference, 0L));
        assertTrue(goodResult.assigned());
        for (Station bad : rejected) {
            DispatchResult result = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(bad),
                    DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1), need, reference, 0L));
            assertFalse(result.assigned(), bad.id().value());
            assertEquals("NEED_REPLAN", result.waitingReason(), bad.id().value());
            assertTrue(result.diagnostics().stream().anyMatch(d -> d.messageKey().startsWith("rts.automation.dispatch.diag.")),
                    bad.id().value());
        }
        // Structure UNKNOWN and maintenance UNKNOWN are both excluded fail-closed.
        Station unknownShape = DispatchFixtures.stationAt("unknown-shape", 0, 2, "mach", 3, 500, true, Set.of(1, 2),
                Evidence.CONFIRMED, TriState.UNKNOWN, TriState.YES, false, true, Set.of());
        DispatchResult shapeResult = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(unknownShape),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1), StageRequirements.none(),
                reference, 0L));
        assertFalse(shapeResult.assigned());
        assertTrue(shapeResult.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".unknown")));
    }

    @Test
    void requiredPortsMustExistBeOwnedAndUnoccupiedAndClaimsBlockUnlessReleased() {
        Station station = DispatchFixtures.station("s1", 0, "mach", 1, Set.of("p1"));
        PortRef free = DispatchFixtures.port("p1", Set.of("s1"));
        PlanStage stage = DispatchFixtures.stage(2, Set.of("p1"));
        DispatchRequest freeRequest = DispatchFixtures.request(stage, List.of(station),
                DispatchFixtures.topology(List.of(free)), List.of(), DispatchFixtures.policy(1));
        DispatchResult assigned = dispatcher.dispatch(freeRequest);
        assertTrue(assigned.assigned());
        assertEquals(Set.of(new PortId("p1")), assigned.assignments().get(0).ports());

        PortRef occupied = DispatchFixtures.port("p1", 0, com.gtnhrts.rts.api.machine.PortKind.ITEM_IN, Set.of("s1"),
                Set.of("other-station"));
        DispatchResult occupiedResult = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(station),
                DispatchFixtures.topology(List.of(occupied)), List.of(), DispatchFixtures.policy(1)));
        assertFalse(occupiedResult.assigned());
        assertEquals("WAIT_PORT", occupiedResult.waitingReason());

        DispatchResult missing = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(station),
                DispatchFixtures.topology(List.of()), List.of(), DispatchFixtures.policy(1)));
        assertFalse(missing.assigned());
        assertEquals("WAIT_PORT", missing.waitingReason());
        DispatchResult notOwner = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(station),
                DispatchFixtures.topology(List.of(DispatchFixtures.port("p1", Set.of("other")))), List.of(),
                DispatchFixtures.policy(1)));
        assertFalse(notOwner.assigned());
        assertEquals("WAIT_PORT", notOwner.waitingReason());

        PortClaim active = new PortClaim("claim-active", "order-x", 0, "group-x", Set.of("p1"), com.gtnhrts.rts.api.plan.ClaimKind.LOAD,
                ClaimState.HELD, 0L);
        DispatchResult claimed = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(station),
                DispatchFixtures.topology(List.of(free)), List.of(active), DispatchFixtures.policy(1)));
        assertFalse(claimed.assigned());
        assertEquals("WAIT_PORT", claimed.waitingReason());
        PortClaim released = new PortClaim("claim-released", "order-x", 0, "group-x", Set.of("p1"), com.gtnhrts.rts.api.plan.ClaimKind.LOAD,
                ClaimState.RELEASED, 0L);
        DispatchResult releasedResult = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(station),
                DispatchFixtures.topology(List.of(free)), List.of(released), DispatchFixtures.policy(1)));
        assertTrue(releasedResult.assigned(), "RELEASED claims do not block");
        // An occupied station is reported as WAIT_OCCUPIED, not as a missing port.
        Station busy = DispatchFixtures.stationAt("s1", 0, 0, "mach", 1, 0, true, Set.of(1), Evidence.CONFIRMED,
                TriState.YES, TriState.YES, true, Set.of("p1"));
        DispatchResult busyResult = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(busy),
                DispatchFixtures.topology(List.of(free)), List.of(), DispatchFixtures.policy(1)));
        assertEquals("WAIT_OCCUPIED", busyResult.waitingReason());
    }
}
