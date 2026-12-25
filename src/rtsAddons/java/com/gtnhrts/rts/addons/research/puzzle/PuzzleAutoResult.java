package com.gtnhrts.rts.addons.research.puzzle;

import java.util.List;
import java.util.Objects;

public record PuzzleAutoResult(PuzzleAutoStopReason reason, int performedSteps, List<PuzzleMove> performedMoves,
        PuzzleBoard finalBoard, PuzzleSolution lastSolution) {
    public PuzzleAutoResult {
        Objects.requireNonNull(reason, "reason");
        performedMoves = List.copyOf(Objects.requireNonNull(performedMoves, "performedMoves"));
        if (performedSteps != performedMoves.size()) {
            throw new IllegalArgumentException("performedSteps must equal performedMoves.size()");
        }
    }

    public boolean completed() {
        return reason == PuzzleAutoStopReason.COMPLETED;
    }
}
