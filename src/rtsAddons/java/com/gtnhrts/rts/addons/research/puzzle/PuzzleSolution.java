package com.gtnhrts.rts.addons.research.puzzle;

import java.util.List;
import java.util.Objects;

public record PuzzleSolution(PuzzleKind kind, PuzzleStatus status, List<PuzzleHint> hints,
        List<PuzzleMove> moves, PuzzleProof proof, String reason) {
    public PuzzleSolution {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(status, "status");
        hints = List.copyOf(Objects.requireNonNull(hints, "hints"));
        moves = List.copyOf(Objects.requireNonNull(moves, "moves"));
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason token required");
        for (PuzzleHint hint : hints) {
            Objects.requireNonNull(hint, "hint");
            if (hint.move().kind() != kind) throw new IllegalArgumentException("hint kind mismatch");
        }
        for (PuzzleMove move : moves) {
            if (move.kind() != kind) throw new IllegalArgumentException("move kind mismatch");
        }
    }

    /** True only when every returned hint carries an exhaustive/unique proof for this board. */
    public boolean hasProvedHints() {
        if (hints.isEmpty()) return false;
        if (status != PuzzleStatus.SOLVED && status != PuzzleStatus.PROGRESS) return false;
        if (status == PuzzleStatus.AMBIGUOUS || status == PuzzleStatus.UNRESOLVED
                || status == PuzzleStatus.UNSUPPORTED || status == PuzzleStatus.NO_SOLUTION) return false;
        for (PuzzleHint hint : hints) {
            if (hint.proof() == null) return false;
        }
        return true;
    }

    public boolean autoEligible() {
        return (status == PuzzleStatus.SOLVED || status == PuzzleStatus.PROGRESS) && !hints.isEmpty();
    }

    public static PuzzleSolution simple(PuzzleKind kind, PuzzleStatus status, String reason) {
        return new PuzzleSolution(kind, status, List.of(), List.of(), null, reason);
    }
}
