package com.gtnhrts.rts.test.autocore.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry.MaintenanceMode;
import com.gtnhrts.rts.autocore.machine.MachinePowerKind;
import com.gtnhrts.rts.autocore.machine.MachineReading;
import com.gtnhrts.rts.autocore.machine.MachineSignature;
import com.gtnhrts.rts.autocore.machine.MachineStationAssembler;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class StationIdStabilityTest {

    private static final Observation OBS = new Observation(11L, 5L, "test", Confidence.CONFIRMED);

    @Test
    void stationIdFollowsTheFrozenFormatAndIsStableAcrossAssemblies() {
        MachineCatalogEntry entry = entry("gt.test", "g.test", true, true, true, 2);
        WorldPos anchor = new WorldPos(-2, new BlockPos(100, 70, -50));
        MachineReading reading = fullReading().itemInSlots(2).build();
        Station first = MachineStationAssembler.assemble(entry, anchor, reading, OBS);
        Station second = MachineStationAssembler.assemble(entry, anchor, reading, OBS);
        assertEquals("gt.test@-2:100,70,-50", first.id().value());
        assertEquals(first, second);
        assertEquals(first.id(), second.id());
        assertTrue(first.ports().isEmpty());
        assertEquals(TriState.YES, first.structure());
        assertEquals(TriState.NO, first.maintenance());
        assertEquals(Evidence.CONFIRMED, first.capability().evidence());

        StationId differentPos = MachineStationAssembler.stationId(
                new WorldPos(-2, new BlockPos(101, 70, -50)), "gt.test");
        StationId differentId = MachineStationAssembler.stationId(anchor, "gt.other");
        StationId differentDimension = MachineStationAssembler.stationId(
                new WorldPos(0, new BlockPos(100, 70, -50)), "gt.test");
        assertNotEquals(first.id(), differentPos);
        assertNotEquals(first.id(), differentId);
        assertNotEquals(first.id(), differentDimension);
    }

    @Test
    void readingDefensivelyCopiesCollectionsAndDefaultsUnknownTriStates() {
        LinkedHashSet<Integer> mutable = new LinkedHashSet<>(java.util.List.of(5, 1, 3));
        MachineReading reading = MachineReading.builder().cleanroom(null).circuits(mutable)
                .controllerItems(Set.of(ItemKey.of("minecraft:crafting_table", 0, ""))).build();
        mutable.add(99);
        assertEquals(Set.of(1, 3, 5), reading.circuits());
        assertEquals(TriState.UNKNOWN, reading.cleanroom());
        assertEquals(TriState.UNKNOWN, reading.powered());
        assertEquals(Set.of(ItemKey.of("minecraft:crafting_table", 0, "")),
                reading.controllerItems());
        assertThrows(UnsupportedOperationException.class, () -> reading.circuits().add(8));
        assertThrows(IllegalArgumentException.class,
                () -> MachineReading.builder().tier(-1).build());
        assertThrows(IllegalArgumentException.class,
                () -> MachineReading.builder().fluidInCapMb(-1).build());
    }

    @Test
    void assemblerRejectsNullInputsAndStationOfDifferentMachineChangesId() {
        MachineCatalogEntry entry = entry("gt.test", "g.test", false, false, false, 0);
        WorldPos anchor = new WorldPos(0, new BlockPos(0, 0, 0));
        assertThrows(NullPointerException.class,
                () -> MachineStationAssembler.assemble(null, anchor, MachineReading.unknown(), OBS));
        Station zero = MachineStationAssembler.assemble(entry, anchor,
                MachineReading.builder().tier(0).heatK(0).itemInSlots(1).itemOutSlots(1)
                        .fluidInSlots(0).fluidOutSlots(0).fluidCaps(0, 0).build(), OBS);
        assertEquals("gt.test@0:0,0,0", zero.id().value());
        assertTrue(zero.structure() == TriState.YES && zero.maintenance() == TriState.YES);
        Station unknownReading = MachineStationAssembler.assemble(entry, anchor,
                MachineReading.unknown(), OBS);
        assertEquals(TriState.YES, unknownReading.structure());
        assertEquals(TriState.YES, unknownReading.maintenance());
    }

    private static MachineReading.Builder fullReading() {
        return MachineReading.builder().tier(3).heatK(0).cleanroom(TriState.NO)
                .circuits(Set.of(1, 4)).itemInSlots(2).itemOutSlots(1).fluidInSlots(0)
                .fluidOutSlots(0).fluidCaps(0, 0).powered(TriState.NO).structure(TriState.YES)
                .maintenance(TriState.YES).active(TriState.YES);
    }

    private static MachineCatalogEntry entry(String id, String group, boolean cleanroom,
            boolean circuit, boolean maintenance, int itemIn) {
        MachineSpec spec = new MachineSpec(id, group, Set.of(RecipeKind.MACHINE), 4, 0,
                cleanroom, circuit, itemIn, 1, 0, 0, 0, 0);
        return new MachineCatalogEntry(spec, MachinePowerKind.NONE, Set.of(),
                Set.of(new MachineSignature("block." + id, null, null)), maintenance,
                maintenance ? MaintenanceMode.REQUIRED : MaintenanceMode.NONE,
                circuit ? new MachineCatalogEntry.CircuitRange(1, 24) : null);
    }
}
