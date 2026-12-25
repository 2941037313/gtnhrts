package com.gtnhrts.rts.addons.research.puzzle;

/**
 * Package-local narrow interaction seam. A future P046/P107 adapter routes one already-confirmed
 * puzzle move; this interface cannot read hidden state or complete a puzzle directly.
 */
@FunctionalInterface
public interface PuzzleInteractionPort {
    boolean perform(PuzzleMove move);
}
