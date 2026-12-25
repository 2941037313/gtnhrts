package com.gtnhrts.rts.addons.research.thaum;

/** Read-only source of the current visible table; implementations must not mutate game state. */
@FunctionalInterface
public interface ResearchObservationSource {
    ResearchReadResult read();
}
