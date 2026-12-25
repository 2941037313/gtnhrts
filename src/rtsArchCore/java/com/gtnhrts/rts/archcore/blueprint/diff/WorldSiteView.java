package com.gtnhrts.rts.archcore.blueprint.diff;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Optional;

/** Single-dimension, bounded read-only world site view; missing/unloaded is never treated as air. */
public interface WorldSiteView {
    int dimension();
    long revision();
    Optional<SiteCell> read(GridPos worldPos);
}
