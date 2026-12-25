package com.gtnhrts.rts.addons.research.puzzle;

/** Explicit per-step user confirmation; the executor never treats a default as approval. */
@FunctionalInterface
public interface PuzzleConfirmation {
    boolean confirm(PuzzleBoard currentBoard, PuzzleHint provedHint);
}
