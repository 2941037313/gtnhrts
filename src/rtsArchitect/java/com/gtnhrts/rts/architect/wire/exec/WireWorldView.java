package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.archcore.wire.model.WireObservedCell;
import com.gtnhrts.rts.archcore.wire.model.WireObservedView;
import com.gtnhrts.rts.archcore.wire.model.WireSiteClass;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Read-only P029 snapshot + injected wire signal view; never forces chunks, writes or guesses. */
public final class WireWorldView implements BuildWorldView, WireObservedView {
    private final int dimension;
    private final WorldSnapshot snapshot;
    private final Map<GridPos, BlockView> blocks = new HashMap<>();
    private final Set<GridPos> machinePositions = new HashSet<>();
    private final WireSignalReader signals;

    public WireWorldView(WorldQuery query, int dimension, GridPos center, int radius, WireSignalReader signals) {
        this.dimension = dimension;
        this.signals = Objects.requireNonNull(signals, "signals");
        if (radius < 0 || radius > 32) throw new IllegalArgumentException("radius");
        Objects.requireNonNull(center, "center");
        WorldSnapshot snap = null;
        if (query != null) {
            try {
                snap = query.snapshot(new ViewScope(dimension,
                        new WorldPos(dimension, new BlockPos(center.x(), center.y(), center.z())), radius));
            } catch (RuntimeException unavailable) {
                snap = null;
            }
        }
        if (snap != null && snap.dimension() != dimension) snap = null;
        this.snapshot = snap;
        if (snap != null) {
            for (BlockView block : snap.blocks()) {
                if (!block.loaded()) continue;
                GridPos pos = new GridPos(block.pos().x(), block.pos().y(), block.pos().z());
                blocks.put(pos, block);
            }
            snap.machines().forEach(m -> machinePositions.add(new GridPos(m.pos().pos().x(),
                    m.pos().pos().y(), m.pos().pos().z())));
        }
    }

    public static WireWorldView unavailable(int dimension) {
        return new WireWorldView(null, dimension, new GridPos(0, 0, 0), 0, pos -> Optional.empty());
    }
    public WorldSnapshot snapshot() { return snapshot; }
    public int dimension() { return dimension; }
    @Override public boolean chunkLoaded(GridPos pos) {
        BlockView block = blocks.get(pos);
        return block != null && block.loaded();
    }
    @Override public BlockIdentity blockAt(GridPos pos) {
        BlockView block = blocks.get(pos);
        return block == null || !block.loaded() ? null
                : new BlockIdentity(block.blockId(), 0, machinePositions.contains(pos) ? "machine" : null);
    }
    @Override public boolean isReplaceable(GridPos pos) {
        BlockView block = blocks.get(pos);
        return block != null && block.loaded() && block.passable() && wireAt(pos).isEmpty();
    }
    @Override public String cableIdAt(GridPos pos) {
        Optional<WireObservedCell> observed = wireAt(pos);
        return observed.map(WireObservedCell::cableId).orElse(null);
    }
    @Override public int connectionsAt(GridPos pos) {
        int mask = wireAt(pos).map(WireObservedCell::connectionMask).orElse(0);
        return Integer.bitCount(mask);
    }
    @Override public long revision() { return snapshot == null ? 0L : snapshot.revision(); }
    @Override public boolean loaded(GridPos pos) { return chunkLoaded(pos); }
    @Override public Optional<WireObservedCell> wireAt(GridPos pos) {
        if (pos == null || !chunkLoaded(pos)) return Optional.empty();
        Optional<WireObservedCell> cell = signals.read(pos);
        if (cell == null || cell.isEmpty()) return Optional.empty();
        WireObservedCell value = cell.get();
        if (value == null || !value.loaded() || !value.pos().equals(pos)) return Optional.empty();
        return Optional.of(value);
    }
    @Override public WireSiteClass siteAt(GridPos pos) {
        if (!chunkLoaded(pos)) return WireSiteClass.UNLOADED;
        if (wireAt(pos).isPresent()) return WireSiteClass.UNKNOWN;
        BlockView block = blocks.get(pos);
        if (block == null) return WireSiteClass.UNLOADED;
        if (machinePositions.contains(pos)) return WireSiteClass.MACHINE;
        if (block.passable()) return WireSiteClass.FREE;
        if (block.tags().contains("rts:replaceable")) return WireSiteClass.REPLACEABLE;
        return WireSiteClass.UNKNOWN;
    }
}
