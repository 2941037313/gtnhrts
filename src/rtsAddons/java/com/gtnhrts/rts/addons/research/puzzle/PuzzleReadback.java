package com.gtnhrts.rts.addons.research.puzzle;

import java.util.Objects;

/**
 * One explicit read of the visible puzzle screen. windowId/generation and playerGeneration are
 * opaque host tokens; any difference across a step means player/window takeover and stops automation.
 */
public record PuzzleReadback(PuzzleBoard board, String windowId, long windowGeneration, long playerGeneration) {
    public PuzzleReadback {
        Objects.requireNonNull(board, "board");
        if (windowId == null || windowId.isBlank()) throw new IllegalArgumentException("windowId required");
        if (windowGeneration < 0 || playerGeneration < 0) throw new IllegalArgumentException("negative generation");
    }
}
