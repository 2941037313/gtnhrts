package com.gtnhrts.rts.test.api.recipeplan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.MachineCapability;
import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.PortKind;
import com.gtnhrts.rts.api.machine.PortRef;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.SharedPortGroup;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class MachineModelContractTest {

    private static final WorldPos POS = new WorldPos(0, new BlockPos(10, 64, -3));
    private static final Observation OBSERVATION = new Observation(20L, 5L, "test.station", Confidence.CONFIRMED);
    private static final StationId STATION_A = new StationId("gt.assembler@0:10,64,-3");
    private static final StationId STATION_B = new StationId("gt.assembler@0:11,64,-3");
    private static final StationId STATION_C = new StationId("gt.assembler@0:12,64,-3");
    private static final PortId PORT_IN = new PortId("in-1");
    private static final PortId PORT_OUT = new PortId("out-1");

    @Test
    void evidenceAndPortKindOrdersAreFrozen() {
        assertEquals(List.of("CONFIRMED", "UNVERIFIED", "UNKNOWN"),
                Arrays.stream(Evidence.values()).map(Enum::name).toList());
        assertEquals(List.of("ITEM_IN", "ITEM_OUT", "FLUID_IN", "FLUID_OUT", "ENERGY", "MAINT"),
                Arrays.stream(PortKind.values()).map(Enum::name).toList());
        assertEquals(List.of("YES", "NO", "UNKNOWN"),
                Arrays.stream(TriState.values()).map(Enum::name).toList());
    }

    @Test
    void machineTriStateIsNotRedefined() {
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("com.gtnhrts.rts.api.machine.TriState"));
        TriState state = TriState.UNKNOWN;
        assertEquals("UNKNOWN", state.name());
    }

    @Test
    void machineSpecCopiesKindsAndValidatesRanges() {
        LinkedHashSet<RecipeKind> kinds = new LinkedHashSet<>(List.of(RecipeKind.MACHINE, RecipeKind.CRAFTING));
        MachineSpec spec = new MachineSpec("gt.assembler", "gt.assembler", kinds,
                5, 4_500, true, true, 4, 4, 2, 2, 16_000, 16_000);
        kinds.clear();

        assertEquals("gt.assembler", spec.machineId());
        assertEquals(List.of(RecipeKind.MACHINE, RecipeKind.CRAFTING), List.copyOf(spec.recipeKinds()));
        assertThrows(UnsupportedOperationException.class, () -> spec.recipeKinds().add(RecipeKind.SMELTING));

        assertThrows(IllegalArgumentException.class,
                () -> new MachineSpec("", "gt.assembler", Set.of(RecipeKind.MACHINE),
                        0, 0, false, false, 0, 0, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineSpec("m", "", Set.of(RecipeKind.MACHINE),
                        0, 0, false, false, 0, 0, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineSpec("m", "g", Set.of(), 0, 0, false, false, 0, 0, 0, 0, 0, 0));
        assertThrows(NullPointerException.class,
                () -> new MachineSpec(null, "g", Set.of(RecipeKind.MACHINE),
                        0, 0, false, false, 0, 0, 0, 0, 0, 0));
        assertThrows(NullPointerException.class,
                () -> new MachineSpec("m", null, Set.of(RecipeKind.MACHINE),
                        0, 0, false, false, 0, 0, 0, 0, 0, 0));
        assertThrows(NullPointerException.class,
                () -> new MachineSpec("m", "g", null, 0, 0, false, false, 0, 0, 0, 0, 0, 0));
        assertThrows(NullPointerException.class,
                () -> new MachineSpec("m", "g", new LinkedHashSet<>(Arrays.asList(RecipeKind.MACHINE, null)),
                        0, 0, false, false, 0, 0, 0, 0, 0, 0));

        assertThrows(IllegalArgumentException.class,
                () -> new MachineSpec("m", "g", Set.of(RecipeKind.MACHINE),
                        -1, 0, false, false, 0, 0, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineSpec("m", "g", Set.of(RecipeKind.MACHINE),
                        0, -1, false, false, 0, 0, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineSpec("m", "g", Set.of(RecipeKind.MACHINE),
                        0, 0, false, false, -1, 0, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineSpec("m", "g", Set.of(RecipeKind.MACHINE),
                        0, 0, false, false, 0, -1, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineSpec("m", "g", Set.of(RecipeKind.MACHINE),
                        0, 0, false, false, 0, 0, -1, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineSpec("m", "g", Set.of(RecipeKind.MACHINE),
                        0, 0, false, false, 0, 0, 0, -1, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineSpec("m", "g", Set.of(RecipeKind.MACHINE),
                        0, 0, false, false, 0, 0, 0, 0, -1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineSpec("m", "g", Set.of(RecipeKind.MACHINE),
                        0, 0, false, false, 0, 0, 0, 0, 0, -1));
    }

    @Test
    void machineCapabilityCopiesSetsAndValidatesEvidence() {
        LinkedHashSet<Integer> circuits = new LinkedHashSet<>(List.of(4, 24));
        LinkedHashSet<String> groups = new LinkedHashSet<>(List.of("gt.assembler", "gt.circuit_assembler"));
        MachineCapability capability = new MachineCapability(
                4, 2_700, true, circuits, 6, 6, 2, 2, 32_000, true, groups, Evidence.CONFIRMED);
        circuits.clear();
        groups.clear();

        assertEquals(List.of(4, 24), List.copyOf(capability.circuits()));
        assertEquals(List.of("gt.assembler", "gt.circuit_assembler"), List.copyOf(capability.recipeGroups()));
        assertEquals(Evidence.CONFIRMED, capability.evidence());
        assertThrows(UnsupportedOperationException.class, () -> capability.circuits().add(1));
        assertThrows(UnsupportedOperationException.class, () -> capability.recipeGroups().add("x"));

        assertThrows(IllegalArgumentException.class,
                () -> new MachineCapability(-1, 0, false, Set.of(), 0, 0, 0, 0, 0, false,
                        Set.of(), Evidence.CONFIRMED));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineCapability(0, -1, false, Set.of(), 0, 0, 0, 0, 0, false,
                        Set.of(), Evidence.CONFIRMED));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineCapability(0, 0, false, Set.of(), -1, 0, 0, 0, 0, false,
                        Set.of(), Evidence.CONFIRMED));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineCapability(0, 0, false, Set.of(), 0, -1, 0, 0, 0, false,
                        Set.of(), Evidence.CONFIRMED));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineCapability(0, 0, false, Set.of(), 0, 0, -1, 0, 0, false,
                        Set.of(), Evidence.CONFIRMED));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineCapability(0, 0, false, Set.of(), 0, 0, 0, -1, 0, false,
                        Set.of(), Evidence.CONFIRMED));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineCapability(0, 0, false, Set.of(), 0, 0, 0, 0, -1, false,
                        Set.of(), Evidence.CONFIRMED));
        assertThrows(IllegalArgumentException.class,
                () -> new MachineCapability(0, 0, false, Set.of(), 0, 0, 0, 0, 0, false,
                        Set.of(""), Evidence.CONFIRMED));
        assertThrows(NullPointerException.class,
                () -> new MachineCapability(0, 0, false, null, 0, 0, 0, 0, 0, false,
                        Set.of(), Evidence.CONFIRMED));
        assertThrows(NullPointerException.class,
                () -> new MachineCapability(0, 0, false, Set.of(), 0, 0, 0, 0, 0, false,
                        null, Evidence.CONFIRMED));
        assertThrows(NullPointerException.class,
                () -> new MachineCapability(0, 0, false, Set.of(), 0, 0, 0, 0, 0, false,
                        Set.of(), null));
        assertThrows(NullPointerException.class,
                () -> new MachineCapability(0, 0, false, Set.of((Integer) null), 0, 0, 0, 0, 0,
                        false, Set.of(), Evidence.CONFIRMED));
        assertThrows(NullPointerException.class,
                () -> new MachineCapability(0, 0, false, Set.of(), 0, 0, 0, 0, 0,
                        false, new LinkedHashSet<>(Arrays.asList("g", null)), Evidence.CONFIRMED));
    }

    @Test
    void stationCopiesPortsAndKeepsWorldTriState() {
        MachineSpec spec = defaultSpec();
        MachineCapability capability = defaultCapability(Evidence.CONFIRMED);
        LinkedHashSet<PortId> ports = new LinkedHashSet<>(List.of(PORT_OUT, PORT_IN));
        Station station = new Station(STATION_A, POS, spec, capability,
                TriState.YES, TriState.UNKNOWN, true, ports, OBSERVATION);
        ports.clear();

        assertEquals(STATION_A, station.id());
        assertEquals(TriState.YES, station.structure());
        assertEquals(TriState.UNKNOWN, station.maintenance());
        assertTrue(station.active());
        assertEquals(List.of(PORT_OUT, PORT_IN), List.copyOf(station.ports()));
        assertThrows(UnsupportedOperationException.class, () -> station.ports().add(new PortId("new")));

        assertThrows(NullPointerException.class,
                () -> new Station(null, POS, spec, capability, TriState.YES, TriState.NO, false,
                        Set.of(), OBSERVATION));
        assertThrows(NullPointerException.class,
                () -> new Station(STATION_A, null, spec, capability, TriState.YES, TriState.NO, false,
                        Set.of(), OBSERVATION));
        assertThrows(NullPointerException.class,
                () -> new Station(STATION_A, POS, null, capability, TriState.YES, TriState.NO, false,
                        Set.of(), OBSERVATION));
        assertThrows(NullPointerException.class,
                () -> new Station(STATION_A, POS, spec, null, TriState.YES, TriState.NO, false,
                        Set.of(), OBSERVATION));
        assertThrows(NullPointerException.class,
                () -> new Station(STATION_A, POS, spec, capability, null, TriState.NO, false,
                        Set.of(), OBSERVATION));
        assertThrows(NullPointerException.class,
                () -> new Station(STATION_A, POS, spec, capability, TriState.YES, null, false,
                        Set.of(), OBSERVATION));
        assertThrows(NullPointerException.class,
                () -> new Station(STATION_A, POS, spec, capability, TriState.YES, TriState.NO, false,
                        null, OBSERVATION));
        assertThrows(NullPointerException.class,
                () -> new Station(STATION_A, POS, spec, capability, TriState.YES, TriState.NO, false,
                        Set.of(), null));
        assertThrows(NullPointerException.class,
                () -> new Station(STATION_A, POS, spec, capability, TriState.YES, TriState.NO, false,
                        new LinkedHashSet<>(Arrays.asList(PORT_IN, null)), OBSERVATION));
    }

    @Test
    void stationAndPortIdsRejectBlank() {
        assertEquals("s", new StationId("s").value());
        assertEquals("p", new PortId("p").value());
        assertThrows(IllegalArgumentException.class, () -> new StationId(""));
        assertThrows(IllegalArgumentException.class, () -> new PortId(""));
        assertThrows(NullPointerException.class, () -> new StationId(null));
        assertThrows(NullPointerException.class, () -> new PortId(null));
    }

    @Test
    void portRefCopiesSetsAndAllowsNullableFluidFilter() {
        LinkedHashSet<StationId> owners = new LinkedHashSet<>(List.of(STATION_B, STATION_A));
        LinkedHashSet<PortId> linked = new LinkedHashSet<>(List.of(PORT_IN, PORT_OUT));
        LinkedHashSet<StationId> occupied = new LinkedHashSet<>(List.of(STATION_C));
        PortRef port = new PortRef(PORT_IN, POS, PortKind.FLUID_IN, 16_000,
                owners, linked, occupied, null);
        owners.clear();
        linked.clear();
        occupied.clear();

        assertEquals(List.of(STATION_B, STATION_A), List.copyOf(port.owners()));
        assertEquals(List.of(PORT_IN, PORT_OUT), List.copyOf(port.linked()));
        assertEquals(List.of(STATION_C), List.copyOf(port.occupiedBy()));
        assertEquals(null, port.fluidFilter());
        assertThrows(UnsupportedOperationException.class, () -> port.owners().add(STATION_C));
        assertThrows(UnsupportedOperationException.class, () -> port.linked().clear());
        assertThrows(UnsupportedOperationException.class, () -> port.occupiedBy().clear());

        PortRef filtered = new PortRef(PORT_OUT, POS, PortKind.ITEM_OUT, 0,
                Set.of(), Set.of(), Set.of(), "minecraft:iron_ingot");
        assertEquals("minecraft:iron_ingot", filtered.fluidFilter());
        assertEquals(0, filtered.capacity());

        assertThrows(IllegalArgumentException.class,
                () -> new PortRef(PORT_IN, POS, PortKind.ITEM_IN, -1, Set.of(), Set.of(), Set.of(), null));
        assertThrows(NullPointerException.class,
                () -> new PortRef(null, POS, PortKind.ITEM_IN, 1, Set.of(), Set.of(), Set.of(), null));
        assertThrows(NullPointerException.class,
                () -> new PortRef(PORT_IN, null, PortKind.ITEM_IN, 1, Set.of(), Set.of(), Set.of(), null));
        assertThrows(NullPointerException.class,
                () -> new PortRef(PORT_IN, POS, null, 1, Set.of(), Set.of(), Set.of(), null));
        assertThrows(NullPointerException.class,
                () -> new PortRef(PORT_IN, POS, PortKind.ITEM_IN, 1, null, Set.of(), Set.of(), null));
        assertThrows(NullPointerException.class,
                () -> new PortRef(PORT_IN, POS, PortKind.ITEM_IN, 1, Set.of(), null, Set.of(), null));
        assertThrows(NullPointerException.class,
                () -> new PortRef(PORT_IN, POS, PortKind.ITEM_IN, 1, Set.of(), Set.of(), null, null));
        assertThrows(NullPointerException.class,
                () -> new PortRef(PORT_IN, POS, PortKind.ITEM_IN, 1,
                        new LinkedHashSet<>(Arrays.asList(STATION_A, null)), Set.of(), Set.of(), null));
        assertThrows(NullPointerException.class,
                () -> new PortRef(PORT_IN, POS, PortKind.ITEM_IN, 1, Set.of(),
                        new LinkedHashSet<>(Arrays.asList(PORT_IN, null)), Set.of(), null));
    }

    @Test
    void sharedPortGroupCopiesSetsAndValidatesGroupId() {
        LinkedHashSet<StationId> members = new LinkedHashSet<>(List.of(STATION_B, STATION_A));
        SharedPortGroup group = new SharedPortGroup("group-1", members,
                Set.of(PORT_IN), new LinkedHashSet<>(List.of(PORT_OUT, new PortId("out-2"))),
                Set.of(new PortId("energy-1")));
        members.clear();

        assertEquals("group-1", group.groupId());
        assertEquals(List.of(STATION_B, STATION_A), List.copyOf(group.members()));
        assertEquals(List.of(PORT_IN), List.copyOf(group.sharedInputs()));
        assertEquals(List.of(PORT_OUT, new PortId("out-2")), List.copyOf(group.sharedOutputs()));
        assertEquals(List.of(new PortId("energy-1")), List.copyOf(group.sharedEnergy()));
        assertThrows(UnsupportedOperationException.class, () -> group.members().clear());
        assertThrows(UnsupportedOperationException.class, () -> group.sharedInputs().clear());
        assertThrows(UnsupportedOperationException.class, () -> group.sharedOutputs().clear());
        assertThrows(UnsupportedOperationException.class, () -> group.sharedEnergy().clear());

        SharedPortGroup empty = new SharedPortGroup("g", Set.of(), Set.of(), Set.of(), Set.of());
        assertTrue(empty.members().isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> new SharedPortGroup("", Set.of(), Set.of(), Set.of(), Set.of()));
        assertThrows(NullPointerException.class,
                () -> new SharedPortGroup(null, Set.of(), Set.of(), Set.of(), Set.of()));
        assertThrows(NullPointerException.class,
                () -> new SharedPortGroup("g", null, Set.of(), Set.of(), Set.of()));
        assertThrows(NullPointerException.class,
                () -> new SharedPortGroup("g", Set.of(), null, Set.of(), Set.of()));
        assertThrows(NullPointerException.class,
                () -> new SharedPortGroup("g", Set.of(), Set.of(), null, Set.of()));
        assertThrows(NullPointerException.class,
                () -> new SharedPortGroup("g", Set.of(), Set.of(), Set.of(), null));
        assertThrows(NullPointerException.class,
                () -> new SharedPortGroup("g", new LinkedHashSet<>(Arrays.asList(STATION_A, null)),
                        Set.of(), Set.of(), Set.of()));
        assertThrows(NullPointerException.class,
                () -> new SharedPortGroup("g", Set.of(),
                        new LinkedHashSet<>(Arrays.asList(PORT_IN, null)), Set.of(), Set.of()));
    }

    @Test
    void portTopologyDeepCopiesAttachmentsAndCollections() {
        PortRef in = new PortRef(PORT_IN, POS, PortKind.ITEM_IN, 16,
                Set.of(STATION_A), Set.of(), Set.of(), null);
        PortRef out = new PortRef(PORT_OUT, POS, PortKind.ITEM_OUT, 16,
                Set.of(STATION_A), Set.of(), Set.of(), null);
        SharedPortGroup group = new SharedPortGroup("g", Set.of(STATION_A), Set.of(), Set.of(), Set.of());
        ArrayList<PortRef> ports = new ArrayList<>(List.of(out, in));
        LinkedHashMap<StationId, Set<PortId>> attachments = new LinkedHashMap<>();
        LinkedHashSet<PortId> stationPorts = new LinkedHashSet<>(List.of(PORT_OUT, PORT_IN));
        attachments.put(STATION_A, stationPorts);
        ArrayList<SharedPortGroup> groups = new ArrayList<>(List.of(group));

        PortTopology topology = new PortTopology("topology-1", 9L, ports, attachments, groups, OBSERVATION);
        ports.clear();
        stationPorts.clear();
        attachments.put(STATION_B, new LinkedHashSet<>(List.of(PORT_IN)));
        groups.clear();

        assertEquals("topology-1", topology.topologyId());
        assertEquals(9L, topology.revision());
        assertEquals(List.of(out, in), topology.ports());
        assertEquals(List.of(group), topology.groups());
        assertEquals(Set.of(STATION_A), topology.attachments().keySet());
        assertEquals(List.of(PORT_OUT, PORT_IN), List.copyOf(topology.attachments().get(STATION_A)));
        assertThrows(UnsupportedOperationException.class, () -> topology.ports().clear());
        assertThrows(UnsupportedOperationException.class, () -> topology.groups().clear());
        assertThrows(UnsupportedOperationException.class, () -> topology.attachments().clear());
        assertThrows(UnsupportedOperationException.class,
                () -> topology.attachments().get(STATION_A).add(PORT_IN));
        assertEquals(OBSERVATION, topology.observation());

        PortTopology empty = new PortTopology("empty", 0L, List.of(), Map.of(), List.of(), OBSERVATION);
        assertTrue(empty.ports().isEmpty());
        assertTrue(empty.attachments().isEmpty());
        assertTrue(empty.groups().isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> new PortTopology("", 0L, List.of(), Map.of(), List.of(), OBSERVATION));
        assertThrows(IllegalArgumentException.class,
                () -> new PortTopology("t", -1L, List.of(), Map.of(), List.of(), OBSERVATION));
        assertThrows(NullPointerException.class,
                () -> new PortTopology("t", 0L, null, Map.of(), List.of(), OBSERVATION));
        assertThrows(NullPointerException.class,
                () -> new PortTopology("t", 0L, List.of(), null, List.of(), OBSERVATION));
        assertThrows(NullPointerException.class,
                () -> new PortTopology("t", 0L, List.of(), Map.of(), null, OBSERVATION));
        assertThrows(NullPointerException.class,
                () -> new PortTopology("t", 0L, List.of(), Map.of(), List.of(), null));
        assertThrows(NullPointerException.class,
                () -> new PortTopology("t", 0L, new ArrayList<>(Arrays.asList(out, null)),
                        Map.of(), List.of(), OBSERVATION));
        LinkedHashMap<StationId, Set<PortId>> badKey = new LinkedHashMap<>();
        badKey.put(null, Set.of(PORT_IN));
        assertThrows(NullPointerException.class,
                () -> new PortTopology("t", 0L, List.of(), badKey, List.of(), OBSERVATION));
        LinkedHashMap<StationId, Set<PortId>> badValue = new LinkedHashMap<>();
        badValue.put(STATION_A, null);
        assertThrows(NullPointerException.class,
                () -> new PortTopology("t", 0L, List.of(), badValue, List.of(), OBSERVATION));
    }

    @Test
    void sharedPortsMustBeExplicit() {
        PortRef first = new PortRef(PORT_IN, POS, PortKind.ITEM_IN, 16,
                Set.of(STATION_A, STATION_B), Set.of(), Set.of(), null);
        PortTopology noExplicitGroup = new PortTopology("no-groups", 1L, List.of(first),
                Map.of(STATION_A, Set.of(PORT_IN), STATION_B, Set.of(PORT_IN)),
                List.of(), OBSERVATION);
        assertTrue(noExplicitGroup.groups().isEmpty(),
                "API stores only explicit groups and never infers sharing from ownership or adjacency");

        SharedPortGroup explicit = new SharedPortGroup("shared-in", Set.of(STATION_A, STATION_B),
                Set.of(PORT_IN), Set.of(), Set.of());
        PortTopology withGroup = new PortTopology("with-group", 1L, List.of(first),
                Map.of(STATION_A, Set.of(PORT_IN), STATION_B, Set.of(PORT_IN)),
                List.of(explicit), OBSERVATION);
        assertEquals(List.of(explicit), withGroup.groups());
    }

    private static MachineSpec defaultSpec() {
        return new MachineSpec("gt.assembler", "gt.assembler", Set.of(RecipeKind.MACHINE),
                5, 4_500, true, true, 4, 4, 2, 2, 16_000, 16_000);
    }

    private static MachineCapability defaultCapability(Evidence evidence) {
        return new MachineCapability(4, 2_700, true, Set.of(1, 4), 4, 4, 2, 2, 16_000,
                true, Set.of("gt.assembler"), evidence);
    }
}
