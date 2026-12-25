package com.gtnhrts.rts.automation.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.MachineView;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.autocore.machine.MachinePowerKind;
import com.gtnhrts.rts.autocore.machine.MachineReading;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MachineScanTest {

    private static final int DIM = 0;
    private static final Observation LIVE = new Observation(10L, 7L, "world.live",
            Confidence.OBSERVED);

    @Test
    void blockLevelStationsUseLoadedBlocksAndTheFirstDeterministicWaterSource() {
        MachineCatalog catalog = MachineCatalogTable.catalog();
        List<BlockView> blocks = List.of(
                block(5, "minecraft:water", true),
                block(0, "minecraft:crafting_table", true),
                block(1, "minecraft:furnace", true),
                block(2, "minecraft:lit_furnace", true),
                block(3, "minecraft:cauldron", true),
                block(4, "minecraft:water", true),
                block(6, "minecraft:flowing_water", true),
                block(7, "galacticraftcore:nasa_workbench", true),
                block(-5, "minecraft:water", false),
                block(8, "minecraft:stone", true));
        WorldSnapshot world = snapshot(7L, 10L, LIVE, blocks, List.of());
        CountingQuery query = new CountingQuery(world);
        AtomicInteger probeCalls = new AtomicInteger();
        StationScanner scanner = new StationScanner(query, pos -> {
            probeCalls.incrementAndGet();
            throw new AssertionError("block stations must not use a tile probe");
        });
        ViewScope scope = new ViewScope(DIM, new WorldPos(DIM, new BlockPos(4, 64, 0)), 4);
        StationScanContext context = StationScanContext.of(scope, 10L, catalog);

        StationScanResult first = scanner.scan(context);
        assertFalse(first.cacheHit());
        assertEquals(0, probeCalls.get());
        List<Station> stations = first.snapshot().stations();
        assertEquals(List.of(
                "crafting.table@0:0,64,0",
                "vanilla.furnace@0:1,64,0",
                "vanilla.furnace@0:2,64,0",
                "cauldron@0:3,64,0",
                "water.source@0:4,64,0",
                "nasa.workbench@0:7,64,0"),
                stations.stream().map(station -> station.id().value()).toList());
        for (Station station : stations) {
            assertEquals(Evidence.CONFIRMED, station.capability().evidence());
            assertEquals(TriState.YES, station.structure());
            assertEquals(TriState.YES, station.maintenance());
            assertTrue(station.capability().powered());
            assertFalse(station.active());
            assertTrue(station.ports().isEmpty());
        }
        assertFalse(first.snapshot().truncated());
        assertTrue(first.snapshot().diagnostics().isEmpty());

        StationScanResult second = scanner.scan(context);
        assertTrue(second.cacheHit());
        assertSame(first.snapshot(), second.snapshot());
        assertEquals(2, query.calls);
        assertEquals(1, scanner.cache().size());
    }

    @Test
    void gtSingleMultiblockAndIc2ReadingsBecomeConfirmedStationsWithThreeStateFields() {
        MachineCatalog catalog = MachineCatalogTable.catalog();
        MachineCatalogEntry macerator = catalog.byId("gt.macerator").orElseThrow();
        MachineCatalogEntry blast = catalog.byId("gt.blastfurnace").orElseThrow();
        MachineCatalogEntry ic2 = catalog.byId("ic2.macerator").orElseThrow();

        MachineReading maceratorReading = readingFor(macerator).tier(3).powered(TriState.YES)
                .structure(TriState.YES).maintenance(TriState.NO).active(TriState.YES).build();
        MachineReading blastReading = readingFor(blast).tier(5).heatK(2_700).cleanroom(TriState.NO)
                .powered(TriState.YES).structure(TriState.YES).maintenance(TriState.NO)
                .active(TriState.YES).build();
        MachineReading ic2Reading = readingFor(ic2).tier(1).powered(TriState.YES)
                .structure(TriState.YES).maintenance(TriState.NO).active(TriState.YES).build();

        BlockPos maceratorPos = new BlockPos(1, 64, 1);
        BlockPos blastPos = new BlockPos(5, 64, 5);
        BlockPos ic2Pos = new BlockPos(9, 64, 9);
        List<MachineView> machines = List.of(
                new MachineView(new WorldPos(DIM, ic2Pos), "ic2.macerator", 1, TriState.YES,
                        TriState.NO, TriState.YES, LIVE),
                new MachineView(new WorldPos(DIM, blastPos), "gt.blastfurnace", 5, TriState.YES,
                        TriState.NO, TriState.YES, LIVE),
                new MachineView(new WorldPos(DIM, maceratorPos), "gt.macerator", 3, TriState.YES,
                        TriState.NO, TriState.YES, LIVE));
        WorldSnapshot world = snapshot(7L, 10L, LIVE, List.of(), machines);
        Map<BlockPos, MachineReading> readings = new HashMap<>();
        readings.put(maceratorPos, maceratorReading);
        readings.put(blastPos, blastReading);
        readings.put(ic2Pos, ic2Reading);
        AtomicInteger probeCalls = new AtomicInteger();
        MachineProbe probe = pos -> {
            probeCalls.incrementAndGet();
            return ProbeResult.of(pos, null, readings.get(pos));
        };
        StationScanner scanner = new StationScanner(new CountingQuery(world), probe);
        ViewScope scope = new ViewScope(DIM, new WorldPos(DIM, new BlockPos(5, 64, 5)), 5);
        StationScanResult result = scanner.scan(StationScanContext.of(scope, 10L, catalog));
        assertEquals(3, probeCalls.get());
        assertEquals(3, result.snapshot().stations().size());
        assertTrue(result.snapshot().diagnostics().isEmpty());
        Map<String, Station> byId = new HashMap<>();
        for (Station station : result.snapshot().stations()) {
            assertEquals(Evidence.CONFIRMED, station.capability().evidence());
            assertTrue(station.active());
            assertTrue(station.ports().isEmpty());
            byId.put(station.spec().machineId(), station);
        }
        Station gtMacerator = byId.get("gt.macerator");
        assertEquals("gt.macerator@0:1,64,1", gtMacerator.id().value());
        assertEquals(3, gtMacerator.capability().tier());
        assertEquals(Set.of(1, 24), gtMacerator.capability().circuits());
        assertEquals(TriState.YES, gtMacerator.structure());
        assertEquals(TriState.YES, gtMacerator.maintenance());
        assertTrue(gtMacerator.capability().powered());

        Station gtBlast = byId.get("gt.blastfurnace");
        assertEquals(5, gtBlast.capability().tier());
        assertEquals(2_700, gtBlast.capability().heatK());
        assertEquals(TriState.YES, gtBlast.structure());
        assertEquals(TriState.YES, gtBlast.maintenance());
        assertFalse(gtBlast.capability().cleanroom());

        Station ic2Station = byId.get("ic2.macerator");
        assertEquals(1, ic2Station.capability().tier());
        assertTrue(ic2Station.capability().circuits().isEmpty());
        assertEquals(TriState.YES, ic2Station.structure());
        assertEquals(TriState.YES, ic2Station.maintenance());
    }

    private static MachineReading.Builder readingFor(MachineCatalogEntry entry) {
        Set<Integer> circuits = null;
        if (entry.spec().circuitCapable()) {
            java.util.TreeSet<Integer> values = new java.util.TreeSet<>();
            values.add(entry.circuitRange().minConfig());
            values.add(entry.circuitRange().maxConfig());
            values.add(25);
            circuits = values;
        }
        return MachineReading.builder().tier(Math.min(3, entry.spec().maxTier()))
                .heatK(entry.spec().maxHeatK() > 0 ? 2_700 : 0)
                .cleanroom(TriState.NO).circuits(circuits)
                .itemInSlots(entry.spec().itemInSlots()).itemOutSlots(entry.spec().itemOutSlots())
                .fluidInSlots(entry.spec().fluidInSlots())
                .fluidOutSlots(entry.spec().fluidOutSlots())
                .fluidCaps(entry.spec().fluidInCapMb(), entry.spec().fluidOutCapMb())
                .powered(entry.powerKind() == MachinePowerKind.ELECTRIC
                        ? TriState.YES : TriState.UNKNOWN)
                .structure(TriState.YES).maintenance(TriState.NO).active(TriState.NO);
    }

    private static BlockView block(int x, String blockId, boolean loaded) {
        return new BlockView(new BlockPos(x, 64, 0), blockId, "m0", loaded, false, false, false,
                false, false, Set.of(), LIVE);
    }

    private static PlayerView player() {
        WorldPos feet = new WorldPos(DIM, new BlockPos(0, 64, 0));
        return new PlayerView(feet, feet, BlockFace.NORTH, true, false, 0L);
    }

    private static WorldSnapshot snapshot(long revision, long tick, Observation observation,
            List<BlockView> blocks, List<MachineView> machines) {
        return new WorldSnapshot(revision, DIM, tick, observation, player(), blocks, machines);
    }

    private static final class CountingQuery implements WorldQuery {
        private final WorldSnapshot snapshot;
        private int calls;

        private CountingQuery(WorldSnapshot snapshot) {
            this.snapshot = snapshot;
        }

        @Override
        public WorldSnapshot snapshot(ViewScope scope) {
            calls++;
            return snapshot;
        }

        @Override
        public long revision() {
            return snapshot.revision();
        }
    }
}
