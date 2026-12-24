package com.gtnhrts.rts.automation.world;

import java.util.Optional;

/** Read-only machine classification seam registered by machine catalog implementations such as P054. */
@FunctionalInterface
public interface MachineClassifier {

    /** Returns empty when this classifier does not claim the block/tile; never guesses a machine id or tri-state. */
    Optional<MachineObservation> classify(RawBlock block, RawTile tile, long tick);
}
