package com.gtnhrts.rts.automation.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

class MachineScanBoundaryTest {

    private static final Observation LIVE = new Observation(5L, 3L, "world.live",
            Confidence.OBSERVED);

    @Test
    void partialSnapshotDowngradesEvidenceAndRecordsScopePartial() {
        Observation partial = new Observation(5L, 3L, "world.partial", Confidence.UNKNOWN);
        WorldSnapshot world = snapshot(3L, 5L, partial,
                List.of(block(0, "minecraft:crafting_table", true, partial)), List.of());
        StationScanner scanner = new StationScanner(new SwitchableQuery(world), pos -> {
            throw new AssertionError("block station must not probe");
        });
        StationScanResult result = scanner.scan(StationScanContext.of(scope(), 5L,
                MachineCatalogTable.catalog()));
        assertFalse(result.snapshot().stations().isEmpty());
        for (Station station : result.snapshot().stations()) {
            assertEquals(Evidence.UNVERIFIED, station.capability().evidence());
        }
        assertTrue(hasReason(result.snapshot().diagnostics(), "scope_partial"));
        assertTrue(hasReason(result.snapshot().diagnostics(), "observation_unverified"));
    }

    @Test
    void worldQueryFailurePropagatesAndNeverCachesAnEmptyResult() {
        WorldSnapshot valid = snapshot(3L, 5L, LIVE,
                List.of(block(0, "minecraft:crafting_table", true, LIVE)), List.of());
        SwitchableQuery query = new SwitchableQuery(valid);
        query.fail = true;
        StationScanner scanner = new StationScanner(query, pos -> {
            throw new AssertionError("block station must not probe");
        });
        StationScanContext context = StationScanContext.of(scope(), 5L,
                MachineCatalogTable.catalog());
        assertThrows(IllegalStateException.class, () -> scanner.scan(context));
        assertEquals(0, scanner.cache().size());
        assertEquals(1, query.calls);

        query.fail = false;
        StationScanResult recovered = scanner.scan(context);
        assertFalse(recovered.cacheHit());
        assertEquals(1, recovered.snapshot().stations().size());
        assertEquals(1, scanner.cache().size());
        assertEquals(2, query.calls);
    }

    @Test
    void knownMachineBlockWithoutMachineViewIsWarnedAndNotGuessed() {
        WorldSnapshot world = snapshot(3L, 5L, LIVE,
                List.of(block(0, "gregtech:gt.blockmachines", true, LIVE)), List.of());
        AtomicInteger probeCalls = new AtomicInteger();
        StationScanner scanner = new StationScanner(new SwitchableQuery(world), pos -> {
            probeCalls.incrementAndGet();
            return ProbeResult.failed(pos, "must_not_be_called");
        });
        StationScanResult result = scanner.scan(StationScanContext.of(scope(), 5L,
                MachineCatalogTable.catalog()));
        assertTrue(result.snapshot().stations().isEmpty());
        assertEquals(0, probeCalls.get());
        PlanDiagnostic diagnostic = diagnosticsWithReason(result.snapshot().diagnostics(),
                "machine_not_classified");
        assertEquals(PlanSeverity.WARN, diagnostic.severity());
        assertTrue(diagnostic.nodeKey().contains("gregtech:gt.blockmachines"));
        assertFalse(hasReason(result.snapshot().diagnostics(), "uncovered_machine_group"));
    }

    @Test
    void unknownMachineViewIsNotGuessedAndDoesNotProbe() {
        WorldSnapshot world = snapshot(3L, 5L, LIVE, List.of(), List.of(
                new MachineView(new WorldPos(0, new BlockPos(1, 64, 1)), "gt.unknown", 2,
                        TriState.YES, TriState.NO, TriState.YES, LIVE)));
        AtomicInteger probeCalls = new AtomicInteger();
        StationScanner scanner = new StationScanner(new SwitchableQuery(world), pos -> {
            probeCalls.incrementAndGet();
            return ProbeResult.failed(pos, "must_not_be_called");
        });
        StationScanResult result = scanner.scan(StationScanContext.of(scope(), 5L,
                MachineCatalogTable.catalog()));
        assertEquals(0, probeCalls.get());
        assertTrue(result.snapshot().stations().isEmpty());
        assertTrue(hasReason(result.snapshot().diagnostics(), "unknown_machine"));
    }

    @Test
    void probeExceptionIsIsolatedAndOtherStationsStillAssemble() {
        MachineCatalog catalog = MachineCatalogTable.catalog();
        MachineCatalogEntry ic2 = catalog.byId("ic2.compressor").orElseThrow();
        BlockPos failingPos = new BlockPos(1, 64, 1);
        BlockPos goodPos = new BlockPos(2, 64, 2);
        WorldSnapshot world = snapshot(3L, 5L, LIVE, List.of(), List.of(
                new MachineView(new WorldPos(0, failingPos), "gt.macerator", 3, TriState.YES,
                        TriState.NO, TriState.YES, LIVE),
                new MachineView(new WorldPos(0, goodPos), "ic2.compressor", 1, TriState.YES,
                        TriState.NO, TriState.YES, LIVE)));
        MachineReading goodReading = readingFor(ic2).tier(1).build();
        MachineProbe probe = pos -> {
            if (pos.equals(failingPos)) {
                throw new IllegalStateException("probe exploded");
            }
            if (pos.equals(goodPos)) {
                return ProbeResult.of(pos, null, goodReading);
            }
            return ProbeResult.failed(pos, "unexpected_position");
        };
        StationScanner scanner = new StationScanner(new SwitchableQuery(world), probe);
        StationScanResult result = scanner.scan(StationScanContext.of(scope(), 5L, catalog));
        assertEquals(2, result.snapshot().stations().size());
        Map<String, Station> byId = new HashMap<>();
        for (Station station : result.snapshot().stations()) {
            byId.put(station.spec().machineId(), station);
        }
        Station failed = byId.get("gt.macerator");
        assertEquals(Evidence.UNVERIFIED, failed.capability().evidence());
        assertEquals(3, failed.capability().tier());
        Station good = byId.get("ic2.compressor");
        assertEquals(Evidence.CONFIRMED, good.capability().evidence());
        assertTrue(hasReason(result.snapshot().diagnostics(), "probe_failed"));
    }

    @Test
    void stationLimitIsExplicitAndKeepsOnlyTheDeterministicPrefix() {
        MachineCatalog craftingOnly = new MachineCatalog("limit.catalog", 1L,
                List.of(MachineCatalogTable.catalog().byId("crafting.table").orElseThrow()));
        WorldSnapshot world = snapshot(3L, 5L, LIVE, List.of(
                block(1, "minecraft:crafting_table", true, LIVE),
                block(0, "minecraft:crafting_table", true, LIVE)), List.of());
        StationScanner scanner = new StationScanner(new SwitchableQuery(world), pos -> {
            throw new AssertionError("block station must not probe");
        });
        ViewScope scope = scope();
        StationScanResult result = scanner.scan(new StationScanContext(scope, 5L, craftingOnly, 1));
        assertTrue(result.snapshot().truncated());
        assertEquals(1, result.snapshot().stations().size());
        assertEquals(0, result.snapshot().stations().get(0).pos().pos().x());
        PlanDiagnostic limit = diagnosticsWithReason(result.snapshot().diagnostics(),
                "limit_exceeded");
        assertEquals(PlanSeverity.ERROR, limit.severity());
        assertEquals(1, limit.args().get("limit"));
        assertEquals(2, limit.args().get("total"));
    }

    @Test
    void probeMachineIdMismatchDropsThatStationWithDiagnostic() {
        MachineCatalogEntry macerator = MachineCatalogTable.catalog().byId("gt.macerator")
                .orElseThrow();
        BlockPos pos = new BlockPos(4, 64, 4);
        WorldSnapshot world = snapshot(3L, 5L, LIVE, List.of(), List.of(
                new MachineView(new WorldPos(0, pos), "gt.macerator", 3, TriState.YES,
                        TriState.NO, TriState.YES, LIVE)));
        StationScanner scanner = new StationScanner(new SwitchableQuery(world),
                requested -> ProbeResult.of(requested, "gt.compressor",
                        readingFor(macerator).tier(3).build()));
        StationScanResult result = scanner.scan(StationScanContext.of(scope(), 5L,
                MachineCatalogTable.catalog()));
        assertTrue(result.snapshot().stations().isEmpty());
        assertTrue(hasReason(result.snapshot().diagnostics(), "probe_mismatch"));
    }

    @Test
    void mcProbeRefusesUnloadedChunksAndMissingTilesWithoutForcingReads() {
        ProbeChunks chunks = new ProbeChunks(false);
        ProbeWorld world = new ProbeWorld(chunks, null);
        McMachineProbe probe = new McMachineProbe(world);
        ProbeResult unloaded = probe.probe(new BlockPos(1, 64, 2));
        assertFalse(unloaded.success());
        assertEquals("not_loaded", unloaded.failure());
        assertEquals(0, world.tileRequests);
        assertEquals(0, unloaded.reading().controllerItems().size());
        assertFalse(unloaded.reading().hasLiveEvidence());

        chunks.exists = true;
        ProbeResult noTile = probe.probe(new BlockPos(1, 64, 2));
        assertEquals("no_tile", noTile.failure());
        assertEquals(1, world.tileRequests);
        assertFalse(noTile.reading().hasLiveEvidence());
    }

    @Test
    void probeAllDefaultPreservesTargetOrder() {
        MachineProbe probe = pos -> ProbeResult.failed(pos, "test_failure");
        List<BlockPos> targets = List.of(new BlockPos(1, 2, 3), new BlockPos(4, 5, 6));
        List<ProbeResult> results = probe.probeAll(targets);
        assertEquals(targets, results.stream().map(ProbeResult::pos).toList());
    }

    private static boolean hasReason(List<PlanDiagnostic> diagnostics, String reason) {
        return diagnostics.stream().anyMatch(d -> d.messageKey()
                .endsWith("." + reason));
    }

    private static PlanDiagnostic diagnosticsWithReason(List<PlanDiagnostic> diagnostics,
            String reason) {
        return diagnostics.stream().filter(d -> d.messageKey().endsWith("." + reason))
                .findFirst().orElseThrow();
    }

    private static ViewScope scope() {
        return new ViewScope(0, new WorldPos(0, new BlockPos(0, 64, 0)), 2);
    }

    private static BlockView block(int x, String blockId, boolean loaded, Observation observation) {
        return new BlockView(new BlockPos(x, 64, 0), blockId, "m0", loaded, false, false, false,
                false, false, Set.of(), observation);
    }

    private static WorldSnapshot snapshot(long revision, long tick, Observation observation,
            List<BlockView> blocks, List<MachineView> machines) {
        WorldPos feet = new WorldPos(0, new BlockPos(0, 64, 0));
        PlayerView player = new PlayerView(feet, feet, BlockFace.NORTH, true, false, 0L);
        return new WorldSnapshot(revision, 0, tick, observation, player, blocks, machines);
    }

    private static MachineReading.Builder readingFor(MachineCatalogEntry entry) {
        Set<Integer> circuits = null;
        if (entry.spec().circuitCapable()) {
            java.util.TreeSet<Integer> values = new java.util.TreeSet<>();
            values.add(entry.circuitRange().minConfig());
            values.add(entry.circuitRange().maxConfig());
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

    private static final class SwitchableQuery implements WorldQuery {
        private WorldSnapshot world;
        private boolean fail;
        private int calls;

        private SwitchableQuery(WorldSnapshot world) {
            this.world = world;
        }

        @Override
        public WorldSnapshot snapshot(ViewScope scope) {
            calls++;
            if (fail) {
                throw new IllegalStateException("RTS-INT-007 no-world");
            }
            return world;
        }

        @Override
        public long revision() {
            return world.revision();
        }
    }

    private static final class ProbeChunks {
        private boolean exists;

        private ProbeChunks(boolean exists) {
            this.exists = exists;
        }

        @SuppressWarnings("unused")
        public boolean chunkExists(int chunkX, int chunkZ) {
            return exists;
        }
    }

    private static final class ProbeWorld {
        private final ProbeChunks chunks;
        private final Object tile;
        private int tileRequests;

        private ProbeWorld(ProbeChunks chunks, Object tile) {
            this.chunks = chunks;
            this.tile = tile;
        }

        @SuppressWarnings("unused")
        public ProbeChunks getChunkProvider() {
            return chunks;
        }

        @SuppressWarnings("unused")
        public Object getTileEntity(int x, int y, int z) {
            tileRequests++;
            return tile;
        }
    }
}
