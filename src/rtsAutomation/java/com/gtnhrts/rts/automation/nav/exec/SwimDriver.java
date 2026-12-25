package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.PathNode;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.LinkedHashSet;
import java.util.Set;

/** Forward in water and jump key as upward swim intent only; never touches lava/door/world. */
public final class SwimDriver {
    public MoveInputPlanner.MoveIntent plan(PathNode node, WorldPos feet, BlockFace facing,
            PathExecutionConfig config) {
        Set<Integer> keys = new LinkedHashSet<>();
        keys.add(config.forwardKey());
        int dy = node.pos().pos().y() - feet.pos().y();
        if (dy > 0) {
            keys.add(config.jumpKey());
        }
        return MoveInputPlanner.make(keys, node, feet, facing, config);
    }
}
