package com.gtnhrts.rts.automation.machine;

import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.MachineView;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.autocore.machine.MachinePowerKind;
import com.gtnhrts.rts.autocore.machine.MachineReading;
import com.gtnhrts.rts.autocore.machine.MachineStationAssembler;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Main-thread read-only station scan. It asks {@link WorldQuery} for one current snapshot,
 * probes only the machine positions in that snapshot, and never mutates the world or forces
 * chunk loading. A failed snapshot read throws and is never cached as an empty world.
 */
public class StationScanner {

    private static final Comparator<MachineView> MACHINE_ORDER = Comparator
            .comparingInt((MachineView view) -> view.pos().dimension())
            .thenComparingInt(view -> view.pos().pos().x())
            .thenComparingInt(view -> view.pos().pos().y())
            .thenComparingInt(view -> view.pos().pos().z())
            .thenComparing(MachineView::machineId);

    private static final Comparator<BlockView> BLOCK_ORDER = Comparator
            .comparingInt((BlockView block) -> block.pos().x())
            .thenComparingInt(block -> block.pos().y())
            .thenComparingInt(block -> block.pos().z())
            .thenComparing(BlockView::blockId)
            .thenComparing(BlockView::stateKey);

    private final WorldQuery worldQuery;
    private final MachineProbe probe;
    private final StationSnapshotCache cache;

    public StationScanner(WorldQuery worldQuery, MachineProbe probe) {
        this(worldQuery, probe, new StationSnapshotCache());
    }

    public StationScanner(WorldQuery worldQuery, MachineProbe probe, StationSnapshotCache cache) {
        this.worldQuery = Objects.requireNonNull(worldQuery, "worldQuery");
        this.probe = Objects.requireNonNull(probe, "probe");
        this.cache = Objects.requireNonNull(cache, "cache");
    }

    public StationSnapshotCache cache() {
        return cache;
    }

    public StationScanResult scan(StationScanContext context) {
        Objects.requireNonNull(context, "context");
        WorldSnapshot world = worldQuery.snapshot(context.scope());
        if (world == null) {
            throw new IllegalStateException("world query returned a null snapshot");
        }
        if (world.dimension() != context.scope().dimension()) {
            throw new IllegalStateException("world snapshot dimension does not match scan scope");
        }
        if (world.tick() != context.tick()) {
            throw new IllegalStateException("world snapshot tick does not match scan context");
        }

        long revision = world.revision();
        long tick = world.tick();
        String scopeKey = StationCacheKey.scopeKey(context.scope());
        StationCacheKey key = new StationCacheKey(revision, tick, scopeKey,
                context.catalog().revision());
        Optional<StationSnapshot> cached = cache.get(key);
        if (cached.isPresent()) {
            return new StationScanResult(cached.get(), true);
        }

        MachineCatalog catalog = context.catalog();
        Observation observation = world.observation();
        List<Station> stations = new ArrayList<>();
        List<PlanDiagnostic> diagnostics = new ArrayList<>();
        boolean partial = observation.confidence() != Confidence.CONFIRMED
                && observation.confidence() != Confidence.OBSERVED;
        if (partial) {
            diagnostics.add(MachineStationDiagnostics.scopePartial(scopeKey,
                    world.dimension(), context.scope().radius()));
        }

        collectBlockStations(world, catalog, observation, stations, diagnostics);
        collectMachineStations(world, catalog, observation, stations, diagnostics);
        reportUnclassifiedMachineBlocks(world, diagnostics);

        StationSnapshot complete = new StationSnapshot(revision, tick, observation, stations,
                diagnostics, false);
        List<Station> limited = complete.stations();
        List<PlanDiagnostic> finalDiagnostics = new ArrayList<>(complete.diagnostics());
        boolean truncated = false;
        if (limited.size() > context.maxStations()) {
            truncated = true;
            limited = limited.subList(0, context.maxStations());
            finalDiagnostics.add(MachineStationDiagnostics.limitExceeded(scopeKey,
                    context.maxStations(), complete.stations().size()));
        }
        StationSnapshot snapshot = new StationSnapshot(revision, tick, observation, limited,
                finalDiagnostics, truncated);
        cache.put(key, snapshot);
        return new StationScanResult(snapshot, false);
    }

    private void collectBlockStations(WorldSnapshot world, MachineCatalog catalog,
            Observation observation, List<Station> stations, List<PlanDiagnostic> diagnostics) {
        List<BlockView> blocks = new ArrayList<>();
        for (BlockView block : world.blocks()) {
            if (block != null) {
                blocks.add(block);
            }
        }
        blocks.sort(BLOCK_ORDER);
        for (MachineCatalogEntry entry : catalog.entries()) {
            if (!MachineCatalogTable.isBlockStation(entry)) {
                continue;
            }
            if ("water.source".equals(entry.machineId())) {
                // A water source station is the first deterministically ordered loaded water block.
                for (BlockView block : blocks) {
                    if (block.loaded() && entry.matches(block.blockId(), block.stateKey(), null)) {
                        assembleBlock(entry, world.dimension(), block.pos(), observation, stations,
                                diagnostics);
                        break;
                    }
                }
                continue;
            }
            for (BlockView block : blocks) {
                if (!block.loaded()) {
                    continue;
                }
                if (entry.matches(block.blockId(), block.stateKey(), null)) {
                    assembleBlock(entry, world.dimension(), block.pos(), observation, stations,
                            diagnostics);
                }
            }
        }
    }

    private void assembleBlock(MachineCatalogEntry entry, int dimension,
            com.gtnhrts.rts.api.world.BlockPos position, Observation observation,
            List<Station> stations, List<PlanDiagnostic> diagnostics) {
        WorldPos anchor = new WorldPos(dimension, position);
        MachineReading reading = blockReading(entry);
        MachineStationAssembler.Assembly assembly = MachineStationAssembler.assembleChecked(entry,
                anchor, reading, observation);
        stations.add(assembly.station());
        diagnostics.addAll(assembly.issues());
    }

    private static MachineReading blockReading(MachineCatalogEntry entry) {
        MachineSpec spec = entry.spec();
        MachineReading.Builder builder = MachineReading.builder()
                .tier(0)
                .heatK(0)
                .cleanroom(TriState.NO)
                .itemInSlots(spec.itemInSlots())
                .itemOutSlots(spec.itemOutSlots())
                .fluidInSlots(spec.fluidInSlots())
                .fluidOutSlots(spec.fluidOutSlots())
                .fluidCaps(spec.fluidInCapMb(), spec.fluidOutCapMb())
                .powered(entry.powerKind() == MachinePowerKind.NONE ? TriState.YES : TriState.UNKNOWN)
                .structure(entry.requiresStructure() ? TriState.UNKNOWN : TriState.YES)
                .maintenance(entry.maintenanceMode() == MachineCatalogEntry.MaintenanceMode.NONE
                        ? TriState.NO : TriState.UNKNOWN)
                .active(TriState.UNKNOWN);
        if (spec.circuitCapable()) {
            Set<Integer> circuits = new java.util.TreeSet<>();
            for (int config = entry.circuitRange().minConfig();
                    config <= entry.circuitRange().maxConfig(); config++) {
                circuits.add(config);
            }
            builder.circuits(circuits);
        } else {
            builder.circuits(null);
        }
        return builder.build();
    }

    private void collectMachineStations(WorldSnapshot world, MachineCatalog catalog,
            Observation observation, List<Station> stations, List<PlanDiagnostic> diagnostics) {
        List<MachineView> views = new ArrayList<>();
        for (MachineView view : world.machines()) {
            if (view != null) {
                views.add(view);
            }
        }
        views.sort(MACHINE_ORDER);
        for (MachineView view : views) {
            Optional<MachineCatalogEntry> found = catalog.byId(view.machineId());
            String stationKey = MachineStationAssembler.stationId(view.pos(), view.machineId()).value();
            if (found.isEmpty()) {
                diagnostics.add(MachineStationDiagnostics.unknownMachine(stationKey, view.machineId()));
                continue;
            }
            MachineCatalogEntry entry = found.get();
            MachineReading reading = readForView(view, stationKey, diagnostics);
            if (reading == null) {
                continue;
            }
            MachineStationAssembler.Assembly assembly = MachineStationAssembler.assembleChecked(entry,
                    view.pos(), reading, observation);
            stations.add(assembly.station());
            diagnostics.addAll(assembly.issues());
        }
    }

    private MachineReading readForView(MachineView view, String stationKey,
            List<PlanDiagnostic> diagnostics) {
        ProbeResult result;
        try {
            result = probe.probe(view.pos().pos());
        } catch (Throwable failure) {
            diagnostics.add(MachineStationDiagnostics.probeFailed(stationKey, "probe_exception"));
            return merge(view, MachineReading.unknown());
        }
        if (result == null) {
            diagnostics.add(MachineStationDiagnostics.probeFailed(stationKey, "probe_null"));
            return merge(view, MachineReading.unknown());
        }
        if (!result.pos().equals(view.pos().pos())) {
            diagnostics.add(MachineStationDiagnostics.probeFailed(stationKey, "probe_position_mismatch"));
            return merge(view, MachineReading.unknown());
        }
        if (result.failure() != null) {
            diagnostics.add(MachineStationDiagnostics.probeFailed(stationKey, result.failure()));
            return merge(view, result.reading());
        }
        if (result.machineId() != null && !result.machineId().equals(view.machineId())) {
            diagnostics.add(MachineStationDiagnostics.probeMismatch(stationKey, view.machineId(),
                    result.machineId()));
            return null;
        }
        return merge(view, result.reading());
    }

    private static MachineReading merge(MachineView view, MachineReading reading) {
        TriState powered = reading.powered() == TriState.UNKNOWN ? view.powered() : reading.powered();
        TriState structure = reading.structure() == TriState.UNKNOWN ? view.formed() : reading.structure();
        TriState maintenance = reading.maintenance() == TriState.UNKNOWN
                ? view.maintenanceDue() : reading.maintenance();
        return MachineReading.builder()
                .tier(reading.tier() == null ? view.tier() : reading.tier())
                .heatK(reading.heatK())
                .cleanroom(reading.cleanroom())
                .circuits(reading.circuits())
                .itemInSlots(reading.itemInSlots())
                .itemOutSlots(reading.itemOutSlots())
                .fluidInSlots(reading.fluidInSlots())
                .fluidOutSlots(reading.fluidOutSlots())
                .fluidInCapMb(reading.fluidInCapMb())
                .fluidOutCapMb(reading.fluidOutCapMb())
                .powered(powered)
                .structure(structure)
                .maintenance(maintenance)
                .active(reading.active())
                .controllerItems(reading.controllerItems())
                .build();
    }

    private void reportUnclassifiedMachineBlocks(WorldSnapshot world, List<PlanDiagnostic> diagnostics,
            Set<WorldPos> machinePositions) {
        for (BlockView block : world.blocks()) {
            if (block == null || !block.loaded() || !MachineCatalogTable.isKnownMachineBlock(block.blockId())) {
                continue;
            }
            WorldPos anchor = new WorldPos(world.dimension(), block.pos());
            if (!machinePositions.contains(anchor)) {
                String node = block.blockId() + "@" + world.dimension() + ":" + block.pos().x() + ","
                        + block.pos().y() + "," + block.pos().z();
                diagnostics.add(MachineStationDiagnostics.machineNotClassified(node, block.blockId()));
            }
        }
    }

    private void reportUnclassifiedMachineBlocks(WorldSnapshot world, List<PlanDiagnostic> diagnostics) {
        Set<WorldPos> machinePositions = new HashSet<>();
        for (MachineView view : world.machines()) {
            if (view != null) {
                machinePositions.add(view.pos());
            }
        }
        reportUnclassifiedMachineBlocks(world, diagnostics, machinePositions);
    }
}
