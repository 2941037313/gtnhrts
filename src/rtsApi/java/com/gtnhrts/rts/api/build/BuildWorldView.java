package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;

/**
 * Read-only world view consumed by planners, drivers, verifiers and routers. Implementations must
 * re-read actual state before side effects; an unloaded chunk is never reported as air or as
 * disconnected. {@code cableIdAt} returns the exact existing wire id or an empty/absent marker as
 * defined by the adapter, and {@code connectionsAt} is the observed connection count for the cell.
 */
public interface BuildWorldView {

    boolean chunkLoaded(GridPos pos);

    BlockIdentity blockAt(GridPos pos);

    boolean isReplaceable(GridPos pos);

    String cableIdAt(GridPos pos);

    int connectionsAt(GridPos pos);

    long revision();
}
