package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.world.ViewScope;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Main-thread live tile identity reader; never touches inventories, forces chunks or caches results. */
public final class WorldTileEntityQueryImpl implements WorldTileEntityQuery {

    private final WorldReadSource source;
    private final WorldQueryPolicy policy;
    private final WorldSnapshotDiagnostics diagnostics;

    public WorldTileEntityQueryImpl(WorldReadSource source, WorldRevisionTracker tracker,
            WorldQueryPolicy policy, List<MachineClassifier> classifiers, DiagnosticSink diagnostics) {
        this.source = Objects.requireNonNull(source, "source");
        Objects.requireNonNull(tracker, "tracker");
        Objects.requireNonNull(classifiers, "classifiers");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.diagnostics = new WorldSnapshotDiagnostics(Objects.requireNonNull(diagnostics, "diagnostics"));
    }

    public WorldTileEntityQueryImpl(WorldReadSource source, WorldRevisionTracker tracker,
            WorldQueryPolicy policy, DiagnosticSink diagnostics) {
        this(source, tracker, policy, List.of(), diagnostics);
    }

    @Override
    public List<TileEntityIdentity> tilesIn(ViewScope scope, long tick) {
        Objects.requireNonNull(scope, "scope");
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        WorldSnapshotAssembler.Bounds bounds = WorldSnapshotAssembler.bounds(scope, source, policy);
        Optional<String> identity = source.worldIdentity();
        if (identity == null || identity.isEmpty()) {
            diagnostics.emit(WorldSnapshotDiagnostics.REASON_NO_WORLD, scope.dimension(), 0,
                    scope.radius(), Severity.ERROR);
            throw new IllegalStateException("RTS-INT-007 no-world: world identity unavailable");
        }
        List<RawTile> raw = source.readTiles(scope);
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<TileEntityIdentity> result = new ArrayList<>();
        for (RawTile tile : raw) {
            if (tile == null || !WorldSnapshotAssembler.inScope(tile.pos().x(), tile.pos().y(),
                    tile.pos().z(), bounds)) {
                continue;
            }
            boolean loaded;
            try {
                loaded = source.chunkLoaded(tile.pos().x() >> 4, tile.pos().z() >> 4);
            } catch (Throwable failure) {
                loaded = false;
            }
            if (!loaded) {
                continue;
            }
            result.add(new TileEntityIdentity(tile.pos(), tile.blockId(), tile.typeId(),
                    tile.inventoryLike()));
        }
        if (result.size() > policy.maxTiles()) {
            throw new IllegalArgumentException("tile count exceeds policy maxTiles");
        }
        result.sort(Comparator.comparingInt((TileEntityIdentity t) -> t.pos().x())
                .thenComparingInt(t -> t.pos().y()).thenComparingInt(t -> t.pos().z())
                .thenComparing(TileEntityIdentity::typeId).thenComparing(TileEntityIdentity::blockId)
                .thenComparing(TileEntityIdentity::inventoryLike));
        return List.copyOf(result);
    }
}
