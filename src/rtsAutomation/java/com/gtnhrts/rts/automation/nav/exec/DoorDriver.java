package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.PathNode;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.LinkedHashSet;
import java.util.Set;

/** Traverses an already-open passable doorway using forward only; never right-clicks a door. */
public final class DoorDriver {
    public MoveInputPlanner.MoveIntent plan(PathNode node, WorldPos feet, BlockFace facing,
            PathExecutionConfig config) {
        Set<Integer> keys = new LinkedHashSet<>();
        keys.add(config.forwardKey());
        return MoveInputPlanner.make(keys, node, feet, facing, config);
    }
}
