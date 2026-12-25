package com.gtnhrts.rts.test.autocore.machine.topology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.PortKind;
import com.gtnhrts.rts.api.machine.PortRef;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.SharedPortGroup;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.autocore.machine.topology.TopologyCodes;
import com.gtnhrts.rts.autocore.machine.topology.TopologyIssue;
import com.gtnhrts.rts.autocore.machine.topology.TopologyRules;
import com.gtnhrts.rts.autocore.machine.topology.TopologyRules.Capacity;
import com.gtnhrts.rts.autocore.machine.topology.TopologySnapshot;
import com.gtnhrts.rts.autocore.machine.topology.TopologyValidation;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class TopologyRulesTest {
    static final StationId A = new StationId("station.a");
    static final StationId B = new StationId("station.b");
    static final Observation OBS = new Observation(10L, 2L, "test", Confidence.OBSERVED);
    static final WorldPos POS = new WorldPos(0, new BlockPos(1, 64, 2));

    static PortId pid(String id) {
        return new PortId(id);
    }

    static PortRef port(String id, PortKind kind, int capacity, StationId... owners) {
        return new PortRef(pid(id), POS, kind, capacity, Set.of(owners), Set.of(), Set.of(), null);
    }

    static SharedPortGroup group(String id, Set<StationId> members, Set<PortId> in, Set<PortId> out,
            Set<PortId> energy) {
        return new SharedPortGroup(id, members, in, out, energy);
    }

    static PortTopology topology(String id, long rev, List<PortRef> ports, List<SharedPortGroup> groups) {
        return new PortTopology(id, rev, ports, Map.of(), groups, OBS);
    }

    @Test
    void adjacentOrSharedWallPortsWithoutExplicitGroupAreIndependentAndNotShared() {
        PortRef first = port("p1", PortKind.ITEM_IN, 64, A);
        PortRef second = port("p2", PortKind.ITEM_IN, 64, B);
        PortTopology topo = topology("t", 1L, List.of(first, second), List.of());
        TopologyValidation validation = TopologyRules.validate(topo);
        assertTrue(validation.valid());
        assertTrue(TopologyRules.explicitSharedPorts(topo, validation).isEmpty());
        assertEquals(128L, TopologyRules.totalPhysicalCapacity(topo, validation).itemInSlots());
        assertEquals(64L, TopologyRules.capacityForOwner(topo, A).orElseThrow().itemInSlots());
        assertEquals(64L, TopologyRules.capacityForOwner(topo, B).orElseThrow().itemInSlots());
        assertTrue(TopologyRules.planEligible(topo, first.id()));
        assertTrue(TopologyRules.planEligible(topo, second.id()));
    }

    @Test
    void samePhysicalWarehouseSharedByTwoControllersCountsCapacityOnceNotPerMachine() {
        PortRef shared = port("shared.in", PortKind.ITEM_IN, 128, A, B);
        SharedPortGroup group = group("shared.inputs", Set.of(A, B), Set.of(shared.id()), Set.of(), Set.of());
        PortTopology topo = topology("t", 1L, List.of(shared), List.of(group));
        TopologyValidation validation = TopologyRules.validate(topo);
        assertTrue(validation.valid(), validation.issues().toString());
        assertEquals(Set.of(shared.id()), TopologyRules.explicitSharedPorts(topo, validation));
        assertEquals(128L, TopologyRules.totalPhysicalCapacity(topo, validation).itemInSlots());
        assertEquals(128L, TopologyRules.sharedGroupCapacity(topo, "shared.inputs").itemInSlots());
        assertEquals(128L, TopologyRules.capacityForOwner(topo, A).orElseThrow().itemInSlots());
        assertEquals(128L, TopologyRules.capacityForOwner(topo, B).orElseThrow().itemInSlots());
        assertTrue(TopologyRules.sharedGroupCapacity(topo, "shared.inputs").itemInSlots() < 256L,
                "never multiply physical capacity by member count");
    }

    @Test
    void sameOwnersWithoutGroupStillNoSharedCapacityAndGroupMissingIsZero() {
        PortRef port = port("p", PortKind.FLUID_IN, 8000, A, B);
        PortTopology topo = topology("t", 1L, List.of(port), List.of());
        assertTrue(TopologyRules.validate(topo).valid());
        assertTrue(TopologyRules.explicitSharedPorts(topo, TopologyRules.validate(topo)).isEmpty());
        assertEquals(0L, TopologyRules.sharedGroupCapacity(topo, "absent").fluidInMb());
        assertEquals(8000L, TopologyRules.totalPhysicalCapacity(topo).fluidInMb());
    }

    @Test
    void sharedInputsOutputsAndEnergyEachHaveTheirOwnUnitsAndEnergyNeverBecomesMaterial() {
        PortRef in = port("in", PortKind.ITEM_IN, 64, A, B);
        PortRef fluid = port("fluid", PortKind.FLUID_OUT, 4000, A, B);
        PortRef out = port("out", PortKind.ITEM_OUT, 32, A, B);
        PortRef energy = port("energy", PortKind.ENERGY, 8192, A, B);
        SharedPortGroup group = group("mix", Set.of(A, B), Set.of(in.id()), Set.of(out.id(), fluid.id()),
                Set.of(energy.id()));
        PortTopology topo = topology("t", 1L, List.of(in, fluid, out, energy), List.of(group));
        TopologyValidation validation = TopologyRules.validate(topo);
        assertTrue(validation.valid(), validation.issues().toString());
        Capacity total = TopologyRules.totalPhysicalCapacity(topo, validation);
        assertEquals(64L, total.itemInSlots());
        assertEquals(32L, total.itemOutSlots());
        assertEquals(4000L, total.fluidOutMb());
        assertEquals(8192L, total.energy());
        assertEquals(64L + 32L + 4000L, total.materialTotal());
        Capacity shared = TopologyRules.sharedGroupCapacity(topo, "mix");
        assertEquals(8192L, shared.energy());
        assertEquals(4096L, shared.materialTotal());
        assertEquals(Set.of(in.id(), fluid.id(), out.id(), energy.id()), TopologyRules.explicitSharedPorts(topo, validation));
        assertTrue(TopologyRules.planEligible(topo, out.id()));
    }

    @Test
    void sharedOutputAndEnergyAreExplicitlyGroupedButTopologyNeverInventsQuantitiesOrMaterial() {
        PortRef out = port("out", PortKind.ITEM_OUT, 16, A, B);
        PortRef energy = port("energy", PortKind.ENERGY, 100, A, B);
        SharedPortGroup group = group("outputs.energy", Set.of(A, B), Set.of(), Set.of(out.id()), Set.of(energy.id()));
        PortTopology topo = topology("t", 1L, List.of(out, energy), List.of(group));
        assertTrue(TopologyRules.validate(topo).valid());
        Capacity shared = TopologyRules.sharedGroupCapacity(topo, "outputs.energy");
        assertEquals(16L, shared.itemOutSlots());
        assertEquals(100L, shared.energy());
        assertEquals(16L, shared.materialTotal());
        assertEquals(Set.of(out.id(), energy.id()), TopologyRules.explicitSharedPorts(topo, TopologyRules.validate(topo)));
        assertEquals(16L, TopologyRules.totalPhysicalCapacity(topo).itemOutSlots());
    }

    @Test
    void sharedEnergyIsNotMergedIntoMaterialAndMaintHasOwnBucket() {
        PortRef maintenance = port("maint", PortKind.MAINT, 2, A);
        PortRef energy = port("energy", PortKind.ENERGY, 2500, A);
        PortTopology topo = topology("t", 1L, List.of(maintenance, energy), List.of());
        Capacity capacity = TopologyRules.totalPhysicalCapacity(topo);
        assertEquals(2500L, capacity.energy());
        assertEquals(2L, capacity.maintenance());
        assertEquals(0L, capacity.materialTotal());
        assertFalse(capacity.itemInSlots() > 0);
    }

    @Test
    void wrongSharedCategoryKindQuarantinesPortAndGroupFromDefaultPlanning() {
        PortRef energy = port("energy", PortKind.ENERGY, 100, A, B);
        PortRef fluidOut = port("fluid.out", PortKind.FLUID_OUT, 1000, A, B);
        SharedPortGroup group = group("bad", Set.of(A, B), Set.of(energy.id()), Set.of(fluidOut.id()),
                Set.of(energy.id()));
        PortTopology topo = topology("t", 1L, List.of(energy, fluidOut), List.of(group));
        TopologyValidation validation = TopologyRules.validate(topo);
        assertFalse(validation.valid());
        assertTrue(validation.issues().stream().anyMatch(i -> i.code().equals(TopologyCodes.CONFLICT)
                && i.detail().equals("kindConflict") && energy.id().value().equals(i.portId())));
        assertFalse(validation.eligible(energy.id()));
        assertFalse(validation.eligible(fluidOut.id()));
        assertFalse(validation.groupEligible("bad"));
        assertFalse(TopologyRules.planEligible(topo, energy.id()));
        assertEquals(0L, TopologyRules.totalPhysicalCapacity(topo, validation).energy());
        assertEquals(0L, TopologyRules.sharedGroupCapacity(topo, "bad").energy());
    }

    @Test
    void ownershipMismatchMissingReferenceAndEmptyMembersAreDiagnosedAndQuarantined() {
        PortRef ownedOnlyA = port("a.only", PortKind.ITEM_IN, 64, A);
        PortRef ownedByBoth = port("both", PortKind.ITEM_IN, 64, A, B);
        SharedPortGroup mismatch = group("mismatch", Set.of(A, B), Set.of(ownedOnlyA.id()), Set.of(), Set.of());
        SharedPortGroup missing = group("missing", Set.of(A), Set.of(pid("not.seen")), Set.of(), Set.of());
        SharedPortGroup emptyMembers = group("empty", Set.of(), Set.of(), Set.of(), Set.of());
        SharedPortGroup orphanOutput = group("bad.owner", Set.of(A), Set.of(), Set.of(ownedByBoth.id()), Set.of());
        PortTopology topo = topology("t", 1L, List.of(ownedOnlyA, ownedByBoth),
                List.of(mismatch, missing, emptyMembers, orphanOutput));
        TopologyValidation validation = TopologyRules.validate(topo);
        assertTrue(validation.issues().stream().anyMatch(i -> i.detail().equals("ownershipMismatch")));
        assertTrue(validation.issues().stream().anyMatch(i -> i.detail().equals("missingGroupPort")));
        assertTrue(validation.issues().stream().anyMatch(i -> i.detail().equals("groupWithoutMembers")));
        assertFalse(validation.groupEligible("mismatch"));
        assertFalse(validation.groupEligible("missing"));
        assertFalse(validation.groupEligible("empty"));
        assertFalse(validation.groupEligible("bad.owner"));
        assertFalse(validation.eligible(ownedOnlyA.id()));
        assertFalse(validation.eligible(ownedByBoth.id()));
        assertEquals(0L, TopologyRules.totalPhysicalCapacity(topo, validation).itemInSlots());
    }

    @Test
    void duplicatePortAndInvalidCapacityOrUnknownOwnerQuarantineEntireId() {
        PortRef first = port("dup", PortKind.ITEM_IN, 64, A);
        PortRef duplicate = port("dup", PortKind.ITEM_IN, 64, A);
        PortRef zero = port("zero", PortKind.FLUID_IN, 0, A);
        PortRef unowned = port("unowned", PortKind.ITEM_OUT, 32);
        PortTopology topo = topology("t", 1L, List.of(first, duplicate, zero, unowned), List.of());
        TopologyValidation validation = TopologyRules.validate(topo);
        assertTrue(validation.issues().stream().anyMatch(i -> i.code().equals(TopologyCodes.DUPLICATE)
                && i.detail().equals("duplicatePort")));
        assertTrue(validation.issues().stream().anyMatch(i -> i.detail().equals("invalidCapacity")));
        assertTrue(validation.issues().stream().anyMatch(i -> i.detail().equals("unknownOwners")));
        assertFalse(validation.eligible(first.id()));
        assertFalse(validation.eligible(zero.id()));
        assertFalse(validation.eligible(unowned.id()));
        assertEquals(0L, TopologyRules.totalPhysicalCapacity(topo, validation).materialTotal());
    }

    @Test
    void duplicateGroupAndSamePortClaimedTwiceAreQuarantinedNotDoubleCounted() {
        PortRef shared = port("shared", PortKind.ITEM_IN, 64, A, B);
        SharedPortGroup first = group("g1", Set.of(A, B), Set.of(shared.id()), Set.of(), Set.of());
        SharedPortGroup second = group("g2", Set.of(A, B), Set.of(shared.id()), Set.of(), Set.of());
        SharedPortGroup duplicate = group("g1", Set.of(A, B), Set.of(), Set.of(), Set.of());
        PortTopology topo = topology("t", 1L, List.of(shared), List.of(first, second, duplicate));
        TopologyValidation validation = TopologyRules.validate(topo);
        assertTrue(validation.issues().stream().anyMatch(i -> i.detail().equals("duplicateGroup")));
        assertTrue(validation.issues().stream().anyMatch(i -> i.detail().equals("duplicateSharedPort")));
        assertFalse(validation.eligible(shared.id()));
        assertFalse(validation.groupEligible("g1"));
        assertFalse(validation.groupEligible("g2"));
        assertEquals(0L, TopologyRules.totalPhysicalCapacity(topo, validation).itemInSlots());
        assertEquals(0L, TopologyRules.sharedGroupCapacity(topo, "g1").itemInSlots());
    }

    @Test
    void snapshotCompletenessAndValidationGatePlanSafety() {
        PortRef valid = port("p", PortKind.ITEM_IN, 64, A);
        PortTopology topo = topology("t", 4L, List.of(valid), List.of());
        TopologySnapshot complete = new TopologySnapshot(topo, 2L, 10L, List.of(), true);
        assertTrue(complete.planSafe());
        assertEquals(4L, complete.revision());
        TopologySnapshot partial = new TopologySnapshot(topo, 2L, 10L,
                List.of(new TopologyIssue(TopologyCodes.PARTIAL, null, null, "truncated")), false);
        assertFalse(partial.planSafe());
        TopologySnapshot issue = new TopologySnapshot(topo, 2L, 10L,
                List.of(new TopologyIssue(TopologyCodes.UNKNOWN, null, null, "sourceUnavailable")), true);
        assertFalse(issue.planSafe());
        assertThrows(UnsupportedOperationException.class, () -> complete.issues().clear());
        assertTrue(complete.validation().valid());
    }

    @Test
    void injectedInvalidDiagnosticsAndNullInputsRejectWithoutPartialObjects() {
        assertThrows(IllegalArgumentException.class, () -> new TopologyIssue("BAD", null, null, "x"));
        assertThrows(IllegalArgumentException.class, () -> new TopologyIssue(TopologyCodes.UNKNOWN, null, null, "free text"));
        assertThrows(IllegalArgumentException.class, () -> new TopologyIssue(TopologyCodes.UNKNOWN, " ", null, "x"));
        assertThrows(IllegalArgumentException.class, () -> new TopologyIssue(TopologyCodes.UNKNOWN, null, "", "x"));
        assertEquals(TopologyCodes.UNKNOWN, new TopologyIssue(TopologyCodes.UNKNOWN, null, null, "x").code());
        assertEquals("rts.automation.machine.topology.x", new TopologyIssue(TopologyCodes.UNKNOWN, null, null, "x").messageKey());
        assertThrows(IllegalArgumentException.class, () -> TopologyRules.validate(null));
        assertThrows(IllegalArgumentException.class, () -> TopologyRules.totalPhysicalCapacity(null));
        assertThrows(IllegalArgumentException.class, () -> TopologyRules.capacityForOwner(topology("t", 0L,
                List.of(), List.of()), null));
        assertThrows(IllegalArgumentException.class, () -> TopologyRules.sharedGroupCapacity(null, "g"));
        assertThrows(IllegalArgumentException.class, () -> new TopologySnapshot(null, 0L, 0L, List.of(), true));
        assertThrows(IllegalArgumentException.class, () -> new TopologySnapshot(topology("t", 0L,
                List.of(), List.of()), -1L, 0L, List.of(), true));
        assertThrows(UnsupportedOperationException.class, () -> complete(topology("t", 0L,
                List.of(), List.of())).validation().quarantinedPorts().add(pid("x")));
        assertEquals(0L, TopologyRules.Capacity.zero().materialTotal());
    }

    private static TopologySnapshot complete(PortTopology topo) {
        return new TopologySnapshot(topo, 0L, 0L, List.of(), true);
    }
}
