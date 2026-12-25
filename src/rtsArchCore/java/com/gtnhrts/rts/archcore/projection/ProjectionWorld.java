package com.gtnhrts.rts.archcore.projection;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import java.util.Map;

/** Read-only world/block-entity observation port; no mutation, NBT write or forced loading. */
public interface ProjectionWorld {
    int dimension();
    long worldRevision();
    boolean chunkLoaded(GridPos pos);
    BlockIdentity blockAt(GridPos pos);
    boolean isReplaceable(GridPos pos);
    boolean configObservable(GridPos pos);
    Map<String, String> configAt(GridPos pos);
}
