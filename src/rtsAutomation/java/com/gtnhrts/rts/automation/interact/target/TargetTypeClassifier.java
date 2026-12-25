package com.gtnhrts.rts.automation.interact.target;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.Optional;

/** Injected target type hint source shared with window identity; no hard-coded container table. */
@FunctionalInterface
public interface TargetTypeClassifier {
    Optional<String> expectedType(WorldSnapshot view, BlockPos target);
}
