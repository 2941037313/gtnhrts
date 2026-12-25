package com.gtnhrts.rts.test.autocore.production.shared;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.ClaimKind;
import com.gtnhrts.rts.api.plan.ClaimState;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import com.gtnhrts.rts.autocore.production.shared.PortClaimScheduler;
import com.gtnhrts.rts.autocore.production.shared.SharedEnergyGate;
import com.gtnhrts.rts.autocore.production.shared.SharedGroupRegistry;
import com.gtnhrts.rts.autocore.production.shared.SharedInputMerger;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P068 E01/E10-ish energy and shared-tank boundaries 4/8/9: capacity-only energy, one liquid, no adjacency. */
final class SharedEnergyCapacityTest {
    private static SharedGroup energy(String id, Set<String> ports, int capacity) {
        return new SharedGroup(id, SharedKind.ENERGY, Set.of("machine-a", "machine-b", "machine-c"), ports, capacity,
                null, "recipe:energy");
    }

    private static SharedGroup tank(String id, String fluid) {
        return new SharedGroup(id, SharedKind.SHARED_TANK, Set.of("tank-user-a", "tank-user-b"), Set.of("p-tank"),
                1, fluid, "recipe:tank");
    }

    @Test
    void energyGateChecksCapacityOnlyAndNeverSerializesParallelMachines() {
        SharedGroup e = energy("g-energy", Set.of("p-energy"), 2);
        SharedEnergyGate gate = new SharedEnergyGate();
        SharedEnergyGate.Decision two = gate.evaluate(e, 0, 2);
        assertTrue(two.allowed());
        assertEquals(2, two.available());
        assertTrue(two.reasonCode().isEmpty());
        SharedEnergyGate.Decision oneLeft = gate.evaluate(e, 1, 1);
        assertTrue(oneLeft.allowed());
        assertEquals(1, oneLeft.available());
        SharedEnergyGate.Decision insufficient = gate.evaluate(e, 2, 1);
        assertFalse(insufficient.allowed());
        assertEquals("RTS-EXEC-006", insufficient.reasonCode());
        assertEquals(0, insufficient.available());
        assertFalse(gate.evaluate(e, 1, 2).allowed());
        assertFalse(gate.allows(e, 2));
        assertThrows(IllegalArgumentException.class, () -> gate.evaluate(e, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> gate.evaluate(e, 0, 0));
        SharedGroup material = new SharedGroup("g-item", SharedKind.INPUT_ITEM, Set.of("m"), Set.of("p-item"), 2,
                null, "recipe:item");
        SharedGroupRegistry.Rejection wrong = assertThrows(SharedGroupRegistry.Rejection.class,
                () -> gate.evaluate(material, 0, 1));
        assertEquals("RTS-EXEC-007", wrong.code());
    }

    @Test
    void schedulerGrantsEnergyUpToCapacityInParallelAndFreesCapacityOnlyOnConfirmedRelease() {
        SharedGroup e = energy("g-energy", Set.of("p-energy"), 2);
        PortClaimScheduler s = new PortClaimScheduler(new SharedGroupRegistry(List.of(e), 3L));
        PortClaim first = s.tryAcquire("order-a", 0, "g-energy", Set.of("p-energy"), ClaimKind.RUN).orElseThrow();
        PortClaim second = s.tryAcquire("order-b", 0, "g-energy", Set.of("p-energy"), ClaimKind.RUN).orElseThrow();
        assertEquals(ClaimState.HELD, first.state());
        assertEquals(ClaimState.HELD, second.state());
        assertNotEquals(first.claimId(), second.claimId());
        assertEquals(2, s.heldBy("g-energy").size());
        assertTrue(s.tryAcquire("order-c", 0, "g-energy", Set.of("p-energy"), ClaimKind.RUN).isEmpty());
        assertTrue(s.waitReason("order-c", 0, "g-energy", Set.of("p-energy"), ClaimKind.RUN)
                .startsWith("RTS-EXEC-006"));
        assertTrue(s.occupiedPorts().isEmpty(), "ENERGY never occupies material ports");
        assertEquals(Set.of("p-energy"), s.ledger().occupiedPorts(), "ledger still remembers the energy claims");

        s.beginRelease(first.claimId());
        assertEquals(ClaimState.RELEASING, s.ledger().find(first.claimId()).orElseThrow().state());
        assertTrue(s.tryAcquire("order-c", 0, "g-energy", Set.of("p-energy"), ClaimKind.RUN).isEmpty(),
                "RELEASING still counts against capacity until confirmed");
        s.confirmReleased(first.claimId());
        PortClaim third = s.tryAcquire("order-c", 0, "g-energy", Set.of("p-energy"), ClaimKind.RUN).orElseThrow();
        assertEquals(ClaimState.HELD, third.state());
        assertEquals(2, s.heldBy("g-energy").size());
        assertTrue(s.tryAcquire("order-d", 0, "g-energy", Set.of("p-energy"), ClaimKind.RUN).isEmpty());
    }

    @Test
    void energyIsNotInputMaterialMergeAndExplicitEnergyGroupWithoutPortsStillUsesCapacity() {
        SharedGroup e = energy("g-energy", Set.of(), 1);
        PortClaimScheduler s = new PortClaimScheduler(new SharedGroupRegistry(List.of(e), 0L));
        PortClaim first = s.tryAcquire("order-a", 0, "g-energy", Set.of(), ClaimKind.RUN).orElseThrow();
        assertEquals(ClaimState.HELD, first.state());
        assertTrue(s.tryAcquire("order-b", 0, "g-energy", Set.of(), ClaimKind.RUN).isEmpty());
        SharedInputMerger merger = s.inputMerger();
        SharedGroupRegistry.Rejection notMerge = assertThrows(SharedGroupRegistry.Rejection.class,
                () -> merger.merge(e, "energy", List.of(new SharedInputMerger.Contribution("order-a", 0, 1)), 100, 0));
        assertEquals("RTS-EXEC-006", notMerge.code());
        assertTrue(s.heldBy("g-energy").contains(first));
        assertTrue(s.occupiedPorts().isEmpty());
    }

    @Test
    void sharedTankAllowsOneLiquidAtATimeAndSwitchesOnlyAfterConfirmedRelease() {
        SharedGroup water = tank("tank-water", "water");
        SharedGroup oil = tank("tank-oil", "oil");
        PortClaimScheduler s = new PortClaimScheduler(new SharedGroupRegistry(List.of(water, oil), 4L));
        PortClaim w = s.tryAcquire("order-water", 0, "tank-water", Set.of("p-tank"), ClaimKind.LOAD).orElseThrow();
        assertTrue(s.tryAcquire("order-oil", 0, "tank-oil", Set.of("p-tank"), ClaimKind.LOAD).isEmpty());
        assertTrue(s.waitReason("order-oil", 0, "tank-oil", Set.of("p-tank"), ClaimKind.LOAD)
                .startsWith("RTS-EXEC-006"));
        assertEquals(List.of(w), s.heldBy("tank-water"));
        // The fluid-key mismatch is reported specifically when two explicit fluid groups share a port.
        String reason = s.waitReason("order-oil", 0, "tank-oil", Set.of("p-tank"), ClaimKind.LOAD);
        assertEquals("RTS-EXEC-006:fluid-conflict", reason);
        s.beginRelease(w.claimId());
        assertEquals(ClaimState.RELEASING, s.ledger().find(w.claimId()).orElseThrow().state());
        assertTrue(s.tryAcquire("order-oil", 0, "tank-oil", Set.of("p-tank"), ClaimKind.LOAD).isEmpty(),
                "a RELEASING tank is not yet confirmed empty; no liquid switch");
        s.confirmReleased(w.claimId());
        assertTrue(s.occupiedPorts().isEmpty());
        PortClaim o = s.tryAcquire("order-oil", 0, "tank-oil", Set.of("p-tank"), ClaimKind.LOAD).orElseThrow();
        assertEquals(ClaimState.HELD, o.state());
        assertTrue(s.waitReason("order-water-2", 0, "tank-water", Set.of("p-tank"), ClaimKind.LOAD)
                .startsWith("RTS-EXEC-006"));
        // Shared tank is not an input merge path and keeps its single-liquid key.
        assertThrows(SharedGroupRegistry.Rejection.class,
                () -> s.inputMerger().merge(water, "water", List.of(new SharedInputMerger.Contribution("order-water", 0, 1)), 5, 0));
    }
}
