package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.world.ViewScope;
import java.util.List;

/** Main-thread live read-only block collision/selection query; never loads chunks or mutates the world. */
public interface WorldCollisionQuery {

    List<BlockCollision> collisionsIn(ViewScope scope, long tick);
}
