package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.world.ViewScope;
import java.util.List;

/** Main-thread live read-only tile-entity identity query; never loads chunks or reads inventory content. */
public interface WorldTileEntityQuery {

    List<TileEntityIdentity> tilesIn(ViewScope scope, long tick);
}
