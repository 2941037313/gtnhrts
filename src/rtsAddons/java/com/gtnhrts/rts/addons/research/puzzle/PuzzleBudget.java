package com.gtnhrts.rts.addons.research.puzzle;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Deterministic work limits plus optional cancellation/deadline; exhaustion is UNRESOLVED, not no-solution. */
public record PuzzleBudget(int maxCells, int maxSearchNodes, int maxBranches, long deadlineNanos,
        BooleanSupplier cancelled) {
    public PuzzleBudget {
        if (maxCells < 1 || maxSearchNodes < 1 || maxBranches < 1 || deadlineNanos < 0) {
            throw new IllegalArgumentException("invalid puzzle budget");
        }
        Objects.requireNonNull(cancelled, "cancelled");
    }

    public static PuzzleBudget defaults() {
        return new PuzzleBudget(PuzzleBoard.MAX_SUPPORTED_CELLS, 200_000, 64, 0L, () -> false);
    }

    public static PuzzleBudget of(int maxCells, int maxSearchNodes, int maxBranches) {
        return new PuzzleBudget(maxCells, maxSearchNodes, maxBranches, 0L, () -> false);
    }

    public PuzzleBudget withDeadlineNanos(long deadline) {
        return new PuzzleBudget(maxCells, maxSearchNodes, maxBranches, deadline, cancelled);
    }

    public PuzzleBudget withCancellation(BooleanSupplier nextCancelled) {
        return new PuzzleBudget(maxCells, maxSearchNodes, maxBranches, deadlineNanos, nextCancelled);
    }

    public boolean expired() {
        return cancelled.getAsBoolean() || (deadlineNanos > 0L && System.nanoTime() >= deadlineNanos);
    }
}
