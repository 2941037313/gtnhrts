package com.gtnhrts.rts.test.autocore.production.dispatch;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.PortKind;
import com.gtnhrts.rts.api.machine.PortRef;
import com.gtnhrts.rts.api.machine.SharedPortGroup;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.ClaimKind;
import com.gtnhrts.rts.api.plan.ClaimState;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import com.gtnhrts.rts.autocore.production.dispatch.Assignment;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchBudget;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchPolicy;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchRequest;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchResult;
import com.gtnhrts.rts.autocore.production.dispatch.SiteDispatcher;
import com.gtnhrts.rts.autocore.production.dispatch.StageRequirements;
import com.gtnhrts.rts.autocore.production.shared.SharedGroupRegistry;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P078 boundaries 4-7: whole-batch parallel dispatch, shared group ownership/capacity and energy. */
final class DispatchParallelSharedTest {
    private final SiteDispatcher dispatcher = new SiteDispatcher();

    private static DispatchPolicy parallel(int maxParallel, int maxBatches, DispatchBudget budget) {
        return new DispatchPolicy(true, false, false, maxParallel, true, budget, false, maxBatches);
    }

    private static PortClaim claim(String id, String group, Set<String> ports) {
        return new PortClaim(id, "order-other", 0, group, ports, ClaimKind.LOAD, ClaimState.HELD, 0L);
    }

    @Test
    void multipleMachinesSplitWholeBatchesCappedByPolicyAndBudget() {
        Station a = DispatchFixtures.station("s-a", 0, "mach", 1, Set.of());
        Station b = DispatchFixtures.station("s-b", 1, "mach", 1, Set.of());
        Station c = DispatchFixtures.station("s-c", 2, "mach", 1, Set.of());
        PlanStage stage = DispatchFixtures.stage(5, Set.of());
        DispatchResult two = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(a, b, c),
                DispatchFixtures.topology(List.of()), List.of(), parallel(2, 4, DispatchBudget.standard())));
        assertTrue(two.assigned());
        assertEquals(2, two.assignments().size());
        assertEquals(5, two.assignments().stream().mapToInt(Assignment::batchCount).sum());
        assertEquals(List.of("s-a", "s-b"), two.assignments().stream().map(x -> x.station().id().value()).toList());
        assertEquals(List.of(3, 2), two.assignments().stream().map(Assignment::batchCount).toList());
        assertTrue(two.assignments().stream().allMatch(x -> x.reason().equals("ALTERNATE")));
        assertTrue(two.assignments().stream().allMatch(x -> x.ports().isEmpty()));

        DispatchResult three = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(a, b, c),
                DispatchFixtures.topology(List.of()), List.of(), parallel(3, 2, DispatchBudget.standard())));
        assertEquals(List.of(2, 2, 1), three.assignments().stream().map(Assignment::batchCount).toList());
        assertEquals(5, three.assignments().stream().mapToInt(Assignment::batchCount).sum());
        DispatchResult one = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(a, b, c),
                DispatchFixtures.topology(List.of()), List.of(), parallel(1, 99, DispatchBudget.standard())));
        assertEquals(1, one.assignments().size());
        assertEquals(5, one.assignments().get(0).batchCount());

        // Two machines of at most 2 batches each cannot cover 5 whole batches.
        DispatchResult insufficient = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(a, b, c),
                DispatchFixtures.topology(List.of()), List.of(), parallel(2, 2, DispatchBudget.standard())));
        assertFalse(insufficient.assigned());
        assertEquals("NEED_REPLAN", insufficient.waitingReason());
        assertEquals(5, stage.batches(), "dispatch never mutates the plan batch count");
    }

    @Test
    void independentPortsMayRunInParallelWithoutInferenceFromSharedWalls() {
        Station left = DispatchFixtures.station("left", 0, "mach", 1, Set.of());
        Station right = DispatchFixtures.station("right", 1, "mach", 1, Set.of());
        PlanStage stage = DispatchFixtures.stage(2, Set.of());
        DispatchResult result = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(left, right),
                DispatchFixtures.topology(List.of()), List.of(), parallel(2, 2, DispatchBudget.standard())));
        assertTrue(result.assigned());
        assertEquals(2, result.assignments().size());
        assertEquals(Set.of("left", "right"),
                Set.copyOf(result.assignments().stream().map(a -> a.station().id().value()).toList()));
        // Same candidate with the same physical required port is never assigned twice in parallel.
        Station p1 = DispatchFixtures.station("p1-station", 0, "mach", 1, Set.of("p1"));
        PortRef ref = DispatchFixtures.port("p1", PortKind.ITEM_IN, Set.of("p1-station"), Set.of());
        DispatchResult ported = dispatcher.dispatch(DispatchFixtures.request(
                DispatchFixtures.stage(2, Set.of("p1")), List.of(p1, p1), DispatchFixtures.topology(List.of(ref)),
                List.of(), parallel(2, 2, DispatchBudget.standard())));
        assertTrue(ported.assigned());
        assertEquals(1, ported.assignments().size(), "duplicate candidate cannot take one physical port twice");
        assertEquals(2, ported.assignments().get(0).batchCount());
    }

    @Test
    void explicitSharedInputCapacityCountsActiveClaimsAndBlocksWhenFull() {
        SharedGroup in = new SharedGroup("in-g", SharedKind.INPUT_ITEM, Set.of("s-in"), Set.of("p-in1", "p-in2"), 2,
                null, "recipe:shared-input");
        SharedGroupRegistry registry = new SharedGroupRegistry(List.of(in), 1L);
        Station station = DispatchFixtures.station("s-in", 0, "mach", 1, Set.of("p-in1"));
        PortRef ref = DispatchFixtures.port("p-in1", PortKind.ITEM_IN, Set.of("s-in"), Set.of());
        PlanStage stage = DispatchFixtures.stage(2, Set.of("p-in1"));
        DispatchPolicy policy = parallel(2, 2, DispatchBudget.standard());
        DispatchResult free = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(station),
                DispatchFixtures.topology(List.of(ref)), List.of(), policy, StageRequirements.none(), null, 0L,
                registry));
        assertTrue(free.assigned());
        DispatchResult oneActive = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(station),
                DispatchFixtures.topology(List.of(ref)), List.of(claim("c1", "in-g", Set.of("p-in2"))), policy,
                StageRequirements.none(), null, 0L, registry));
        assertTrue(oneActive.assigned(), "one of two capacity units remains, claim is on the other explicit port");
        DispatchResult full = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(station),
                DispatchFixtures.topology(List.of(ref)), List.of(claim("c1", "in-g", Set.of("p-in2")),
                        claim("c2", "in-g", Set.of("p-in2"))), policy, StageRequirements.none(), null, 0L, registry));
        assertFalse(full.assigned());
        assertEquals("WAIT_PORT", full.waitingReason());
        assertTrue(full.diagnostics().stream().anyMatch(d -> d.messageKey().endsWith(".wait_port")));
    }

    @Test
    void sharedOutputActiveOwnershipBlocksEvenWhenClaimIsOnAnotherGroupPortOrTopologyGroup() {
        SharedGroup out = new SharedGroup("out-g", SharedKind.OUTPUT_ITEM, Set.of("s-out"), Set.of("p-out1", "p-out2"),
                2, null, "recipe:shared-out");
        SharedGroupRegistry registry = new SharedGroupRegistry(List.of(out), 1L);
        Station station = DispatchFixtures.station("s-out", 0, "mach", 1, Set.of("p-out1"));
        PortRef p1 = DispatchFixtures.port("p-out1", PortKind.ITEM_OUT, Set.of("s-out"), Set.of());
        PortRef p2 = DispatchFixtures.port("p-out2", PortKind.ITEM_OUT, Set.of("s-out"), Set.of());
        PlanStage stage = DispatchFixtures.stage(2, Set.of("p-out1"));
        DispatchPolicy policy = parallel(2, 2, DispatchBudget.standard());
        DispatchResult free = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(station),
                DispatchFixtures.topology(List.of(p1, p2)), List.of(), policy, StageRequirements.none(), null, 0L,
                registry));
        assertTrue(free.assigned());
        DispatchResult owned = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(station),
                DispatchFixtures.topology(List.of(p1, p2)), List.of(claim("owner", "out-g", Set.of("p-out2"))), policy,
                StageRequirements.none(), null, 0L, registry));
        assertFalse(owned.assigned(), "one shared output group owner blocks another claimant");
        assertEquals("WAIT_PORT", owned.waitingReason());

        // P055 explicit SharedPortGroup fallback: active claim on a sibling output port blocks.
        SharedPortGroup topoOut = DispatchFixtures.topoGroup("tg-out", Set.of("s-out"), Set.of(), Set.of("p-out1", "p-out2"),
                Set.of());
        DispatchResult topologyOwned = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(station),
                DispatchFixtures.topology(2L, List.of(p1, p2), List.of(topoOut)),
                List.of(claim("owner", "some-other-id", Set.of("p-out2"))), policy));
        assertFalse(topologyOwned.assigned());
        assertEquals("WAIT_PORT", topologyOwned.waitingReason());
    }

    @Test
    void explicitEnergyGroupAllowsParallelCapacityAndIgnoresMaterialPortOccupancy() {
        SharedGroup energy = new SharedGroup("en-g", SharedKind.ENERGY, Set.of("e1", "e2", "e3"), Set.of("p-en"), 2,
                null, "recipe:energy");
        SharedGroupRegistry registry = new SharedGroupRegistry(List.of(energy), 1L);
        Station e1 = DispatchFixtures.station("e1", 0, "mach", 1, Set.of("p-en"));
        Station e2 = DispatchFixtures.station("e2", 1, "mach", 1, Set.of("p-en"));
        Station e3 = DispatchFixtures.station("e3", 2, "mach", 1, Set.of("p-en"));
        PortRef ref = DispatchFixtures.port("p-en", PortKind.ENERGY, Set.of("e1", "e2", "e3"), Set.of());
        PlanStage stage = DispatchFixtures.stage(2, Set.of("p-en"));
        DispatchResult parallel = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(e1, e2, e3),
                DispatchFixtures.topology(List.of(ref)), List.of(), parallel(3, 2, DispatchBudget.standard()),
                StageRequirements.none(), null, 0L, registry));
        assertTrue(parallel.assigned());
        assertEquals(2, parallel.assignments().size(), "energy capacity is 2, third cannot be granted");
        assertEquals(Set.of(new PortId("p-en")),
                parallel.assignments().stream().flatMap(a -> a.ports().stream()).collect(java.util.stream.Collectors.toSet()));
        assertTrue(parallel.assignments().stream().allMatch(a -> a.batchCount() == 1));
        DispatchResult full = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(e1),
                DispatchFixtures.topology(List.of(ref)), List.of(claim("en1", "en-g", Set.of("p-en")),
                        claim("en2", "en-g", Set.of("p-en"))), parallel(1, 2, DispatchBudget.standard()),
                StageRequirements.none(), null, 0L, registry));
        assertFalse(full.assigned());
        assertEquals("WAIT_PORT", full.waitingReason());

        // Topology-only sharedEnergy has no capacity table: it is not serialized by adjacency.
        SharedPortGroup topologyEnergy = DispatchFixtures.topoGroup("tg-en", Set.of("e1", "e2"), Set.of(), Set.of(),
                Set.of("p-en"));
        DispatchResult topologyParallel = dispatcher.dispatch(DispatchFixtures.request(stage, List.of(e1, e2),
                DispatchFixtures.topology(1L, List.of(ref), List.of(topologyEnergy)), List.of(),
                parallel(2, 2, DispatchBudget.standard())));
        assertTrue(topologyParallel.assigned());
        assertEquals(2, topologyParallel.assignments().size());
    }
}
