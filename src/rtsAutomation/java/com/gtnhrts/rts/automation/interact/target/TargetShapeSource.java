package com.gtnhrts.rts.automation.interact.target;

import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.interact.BlockShape;
import java.util.Optional;

/** Read-only target geometry port; absence means unavailable/unknown, never a guessed shape. */
@FunctionalInterface
public interface TargetShapeSource {
    Optional<BlockShape> read(WorldSnapshot view, WorldPos target);
}
