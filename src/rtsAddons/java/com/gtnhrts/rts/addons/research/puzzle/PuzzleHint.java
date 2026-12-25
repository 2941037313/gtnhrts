package com.gtnhrts.rts.addons.research.puzzle;

import java.util.List;
import java.util.Objects;

/** One proved step with its reason; UI reads kind/move/proof directly or localizes its own copy. */
public record PuzzleHint(PuzzleHintKind kind, PuzzleMove move, List<CellRef> cells, PuzzleProof proof) {
    public record CellRef(int row, int col) {
        public CellRef {
            if (row < 0 || col < 0) throw new IllegalArgumentException("row/col must be >= 0");
        }
    }

    public PuzzleHint {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(move, "move");
        Objects.requireNonNull(proof, "proof");
        switch (kind) {
            case SAFE_CLICK -> require(move.action() == PuzzleAction.REVEAL, "SAFE_CLICK needs REVEAL");
            case MINE_FLAG -> require(move.action() == PuzzleAction.FLAG, "MINE_FLAG needs FLAG");
            case DIGIT_PLACE -> require(move.action() == PuzzleAction.PLACE_DIGIT, "DIGIT_PLACE needs PLACE_DIGIT");
            case TOGGLE -> require(move.action() == PuzzleAction.TOGGLE, "TOGGLE needs TOGGLE");
        }
        List<CellRef> refs = cells == null || cells.isEmpty()
                ? List.of(new CellRef(move.row(), move.col())) : List.copyOf(cells);
        for (CellRef ref : refs) Objects.requireNonNull(ref, "cell");
        cells = refs;
    }

    public static PuzzleHint of(PuzzleHintKind kind, PuzzleMove move, PuzzleProof proof) {
        return new PuzzleHint(kind, move, List.of(new CellRef(move.row(), move.col())), proof);
    }

    public HintAction action() {
        return new HintAction(kind, move, proof.kind());
    }

    public record HintAction(PuzzleHintKind kind, PuzzleMove move, PuzzleProofKind proofKind) {
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
