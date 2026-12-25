package com.gtnhrts.rts.automation.storage.registry.fakes;

import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.world.TileEntityIdentity;
import com.gtnhrts.rts.automation.world.WorldTileEntityQuery;
import java.util.List;

/** Deterministic read-only world query + TE query double for P031 tests. */
public final class FakeWorldQuery implements WorldQuery, WorldTileEntityQuery {

    public WorldSnapshot snapshot;
    public long revision;
    public List<TileEntityIdentity> tiles = List.of();
    public RuntimeException snapshotFailure;
    public RuntimeException revisionFailure;
    public RuntimeException tileFailure;
    public int snapshotCalls;
    public int revisionCalls;
    public int tileCalls;
    public ViewScope lastSnapshotScope;
    public ViewScope lastTileScope;
    public long lastTileTick = -1L;

    public FakeWorldQuery(WorldSnapshot snapshot, long revision) {
        this.snapshot = snapshot;
        this.revision = revision;
    }

    @Override
    public WorldSnapshot snapshot(ViewScope scope) {
        snapshotCalls++;
        lastSnapshotScope = scope;
        if (snapshotFailure != null) {
            throw snapshotFailure;
        }
        return snapshot;
    }

    @Override
    public long revision() {
        revisionCalls++;
        if (revisionFailure != null) {
            throw revisionFailure;
        }
        return revision;
    }

    @Override
    public List<TileEntityIdentity> tilesIn(ViewScope scope, long tick) {
        tileCalls++;
        lastTileScope = scope;
        lastTileTick = tick;
        if (tileFailure != null) {
            throw tileFailure;
        }
        return tiles;
    }
}
