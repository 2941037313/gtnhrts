package com.gtnhrts.rts.automation.interact.actions;

import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.Optional;

/** Read-only injected main-hand/off-hand probe; never swaps hands, consumes or repairs tools. */
@FunctionalInterface
public interface HeldToolProbe {
    enum Hand { MAIN, OFF }
    Optional<HeldToolView> read(WorldSnapshot view, Hand hand);
}
