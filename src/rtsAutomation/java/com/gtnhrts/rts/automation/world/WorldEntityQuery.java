package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.world.ViewScope;
import java.util.List;

/** Main-thread live read-only entity occupancy query; never loads chunks or caches results. */
public interface WorldEntityQuery {

    List<EntityOccupancy> entitiesIn(ViewScope scope, long tick);
}
