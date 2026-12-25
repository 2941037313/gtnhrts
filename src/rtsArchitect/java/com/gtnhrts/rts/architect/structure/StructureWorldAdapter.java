package com.gtnhrts.rts.architect.structure;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.archcore.structure.*;
import java.util.*;

/** Pure snapshot adapter: constructs a ReadOnly BuildWorldView + P084 FormationEvidence without world access/writes. */
public final class StructureWorldAdapter {
    private StructureWorldAdapter() { }
    public record Adaptation(BuildWorldView view, FormationEvidence evidence, boolean dimensionMismatch,
            boolean revisionMismatch, List<FormationIssue> issues) { }
    public static Adaptation adapt(StructureSpec spec, BuildSite site, WorldSnapshot snapshot, ControllerFacts controller,
            boolean orientationValid, List<FormationIssue> scanIssues) {
        Objects.requireNonNull(spec, "spec"); Objects.requireNonNull(site, "site"); Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(controller, "controller");
        Map<BlockPos, BlockView> blocks = new HashMap<>();
        for (BlockView block : snapshot.blocks()) if (block != null) blocks.put(block.pos(), block);
        Map<BlockPos, String> machines = new HashMap<>();
        for (MachineView machine : snapshot.machines()) if (machine != null && machine.pos().dimension() == snapshot.dimension())
            machines.put(machine.pos().pos(), machine.machineId());
        BuildWorldView view = new BuildWorldView() {
            @Override public boolean chunkLoaded(GridPos pos) {
                BlockView block = blocks.get(new BlockPos(pos.x(), pos.y(), pos.z()));
                return block != null && block.loaded() && observationReadable(snapshot.observation());
            }
            @Override public BlockIdentity blockAt(GridPos pos) {
                BlockView block = blocks.get(new BlockPos(pos.x(), pos.y(), pos.z()));
                if (block == null || !block.loaded()) return null;
                String machineId = machines.get(block.pos());
                return new BlockIdentity(block.blockId(), parseMeta(block.stateKey()), machineId);
            }
            @Override public boolean isReplaceable(GridPos pos) { return false; }
            @Override public String cableIdAt(GridPos pos) { return ""; }
            @Override public int connectionsAt(GridPos pos) { return 0; }
            @Override public long revision() { return snapshot.revision(); }
        };
        TreeMap<GridPos, FormationEvidence.ObservedCell> cells = new TreeMap<>(StructureTemplate.GRID_ORDER);
        boolean readableSnapshot = observationReadable(snapshot.observation());
        for (Map.Entry<GridPos, StructurePart> e : spec.parts().entrySet()) {
            GridPos local = e.getKey();
            GridPos world = new GridPos(site.targetMin().x() + local.x(), site.targetMin().y() + local.y(),
                    site.targetMin().z() + local.z());
            BlockView block = blocks.get(new BlockPos(world.x(), world.y(), world.z()));
            CellObservation obs;
            if (!site.chunksLoaded() || !readableSnapshot || block == null || !block.loaded()) obs = CellObservation.UNKNOWN;
            else if (e.getValue().acceptedBlockIds().contains(block.blockId())) obs = CellObservation.MATCH;
            else if (isAir(block.blockId())) obs = CellObservation.MISSING;
            else obs = CellObservation.MISMATCH;
            cells.put(local, new FormationEvidence.ObservedCell(obs, world));
        }
        boolean chunksLoaded = site.chunksLoaded() && readableSnapshot;
        FormationEvidence evidence = new FormationEvidence(spec.structureId(), chunksLoaded, cells, controller,
                orientationValid, scanIssues == null ? List.of() : scanIssues, site.anchorCell(), snapshot.revision(), snapshot.tick());
        return new Adaptation(view, evidence, snapshot.dimension() != site.dimension(),
                snapshot.revision() != site.worldRevision(), List.of());
    }
    private static boolean observationReadable(Observation observation) {
        return observation != null && (observation.confidence() == Confidence.CONFIRMED || observation.confidence() == Confidence.OBSERVED);
    }
    private static boolean isAir(String blockId) {
        return blockId != null && (blockId.equals("minecraft:air") || blockId.endsWith(":air") || blockId.isEmpty());
    }
    private static int parseMeta(String stateKey) {
        if (stateKey == null || stateKey.isEmpty()) return 0;
        try {
            int value = Integer.parseInt(stateKey);
            return value >= 0 ? value : 0;
        } catch (NumberFormatException nonNumeric) { return 0; }
    }
}
