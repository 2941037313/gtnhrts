package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.ViewScope;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Main-thread live collision/selection reader. Unloaded or unreadable cells are explicit unknown, never air. */
public final class WorldCollisionQueryImpl implements WorldCollisionQuery {

    private final WorldReadSource source;
    private final WorldQueryPolicy policy;
    private final WorldSnapshotDiagnostics diagnostics;

    public WorldCollisionQueryImpl(WorldReadSource source, WorldRevisionTracker tracker,
            WorldQueryPolicy policy, List<MachineClassifier> classifiers, DiagnosticSink diagnostics) {
        this.source = Objects.requireNonNull(source, "source");
        Objects.requireNonNull(tracker, "tracker");
        Objects.requireNonNull(classifiers, "classifiers");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.diagnostics = new WorldSnapshotDiagnostics(Objects.requireNonNull(diagnostics, "diagnostics"));
    }

    public WorldCollisionQueryImpl(WorldReadSource source, WorldRevisionTracker tracker,
            WorldQueryPolicy policy, DiagnosticSink diagnostics) {
        this(source, tracker, policy, List.of(), diagnostics);
    }

    @Override
    public List<BlockCollision> collisionsIn(ViewScope scope, long tick) {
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
        List<BlockCollision> result = new ArrayList<>();
        int failures = 0;
        for (BlockPos pos : WorldSnapshotAssembler.positions(bounds)) {
            boolean chunkLoaded;
            try {
                chunkLoaded = source.chunkLoaded(pos.x() >> 4, pos.z() >> 4);
            } catch (Throwable failure) {
                chunkLoaded = false;
            }
            if (!chunkLoaded) {
                result.add(new BlockCollision(pos, false, List.of(), List.of()));
                continue;
            }
            try {
                RawBlock raw = source.readBlock(pos.x(), pos.y(), pos.z());
                if (raw == null) {
                    throw new IllegalStateException("null raw block");
                }
                List<Box> collisions = List.copyOf(source.collisionBoxes(pos.x(), pos.y(), pos.z()));
                List<Box> selections = List.copyOf(source.selectionBoxes(pos.x(), pos.y(), pos.z()));
                result.add(new BlockCollision(pos, true, collisions, selections));
            } catch (Throwable failure) {
                failures++;
                result.add(new BlockCollision(pos, false, List.of(), List.of()));
            }
        }
        if (failures > 0) {
            diagnostics.emit(WorldSnapshotDiagnostics.REASON_BLOCK_READ_FAILED, scope.dimension(),
                    failures, scope.radius(), Severity.WARN);
        }
        return List.copyOf(result);
    }
}
