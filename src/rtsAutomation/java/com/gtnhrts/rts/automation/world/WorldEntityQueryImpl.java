package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Main-thread live entity occupancy reader; filters to loaded in-scope anchors without forcing chunks. */
public final class WorldEntityQueryImpl implements WorldEntityQuery {

    private final WorldReadSource source;
    private final WorldQueryPolicy policy;
    private final WorldSnapshotDiagnostics diagnostics;

    public WorldEntityQueryImpl(WorldReadSource source, WorldRevisionTracker tracker,
            WorldQueryPolicy policy, List<MachineClassifier> classifiers, DiagnosticSink diagnostics) {
        this.source = Objects.requireNonNull(source, "source");
        Objects.requireNonNull(tracker, "tracker");
        Objects.requireNonNull(classifiers, "classifiers");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.diagnostics = new WorldSnapshotDiagnostics(Objects.requireNonNull(diagnostics, "diagnostics"));
    }

    public WorldEntityQueryImpl(WorldReadSource source, WorldRevisionTracker tracker,
            WorldQueryPolicy policy, DiagnosticSink diagnostics) {
        this(source, tracker, policy, List.of(), diagnostics);
    }

    @Override
    public List<EntityOccupancy> entitiesIn(ViewScope scope, long tick) {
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
        List<RawEntity> raw = source.readEntities(scope);
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<EntityOccupancy> result = new ArrayList<>();
        for (RawEntity entity : raw) {
            if (entity == null) {
                continue;
            }
            WorldPos anchor = entity.anchor();
            if (anchor.dimension() != scope.dimension()
                    || !WorldSnapshotAssembler.inScope(anchor.pos().x(), anchor.pos().y(),
                            anchor.pos().z(), bounds)) {
                continue;
            }
            boolean loaded;
            try {
                loaded = source.chunkLoaded(anchor.pos().x() >> 4, anchor.pos().z() >> 4);
            } catch (Throwable failure) {
                loaded = false;
            }
            if (!loaded) {
                continue;
            }
            result.add(new EntityOccupancy(anchor, entity.box(), entity.typeId(), entity.player()));
        }
        if (result.size() > policy.maxEntities()) {
            throw new IllegalArgumentException("entity count exceeds policy maxEntities");
        }
        result.sort(Comparator.comparingInt((EntityOccupancy e) -> e.anchor().dimension())
                .thenComparingInt(e -> e.anchor().pos().x()).thenComparingInt(e -> e.anchor().pos().y())
                .thenComparingInt(e -> e.anchor().pos().z()).thenComparing(EntityOccupancy::typeId)
                .thenComparing(EntityOccupancy::player));
        return List.copyOf(result);
    }
}
