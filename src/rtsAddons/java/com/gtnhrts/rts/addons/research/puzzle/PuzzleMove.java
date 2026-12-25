package com.gtnhrts.rts.addons.research.puzzle;

import java.util.Objects;

public record PuzzleMove(PuzzleKind kind, PuzzleAction action, int row, int col, int digit) {
    public PuzzleMove {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(action, "action");
        if (row < 0 || col < 0) throw new IllegalArgumentException("row/col must be >= 0");
        if (digit < 0 || digit > 9) throw new IllegalArgumentException("digit must be 0..9");
        switch (action) {
            case PLACE_DIGIT -> {
                if (kind != PuzzleKind.SUDOKU || digit < 1) throw new IllegalArgumentException("invalid digit move");
            }
            case REVEAL, FLAG -> {
                if (kind != PuzzleKind.MINESWEEPER || digit != 0) throw new IllegalArgumentException("invalid mine move");
            }
            case TOGGLE -> {
                if (kind != PuzzleKind.LIGHTS_OUT || digit != 0) throw new IllegalArgumentException("invalid toggle move");
            }
        }
    }

    public static PuzzleMove reveal(int row, int col) {
        return new PuzzleMove(PuzzleKind.MINESWEEPER, PuzzleAction.REVEAL, row, col, 0);
    }

    public static PuzzleMove flag(int row, int col) {
        return new PuzzleMove(PuzzleKind.MINESWEEPER, PuzzleAction.FLAG, row, col, 0);
    }

    public static PuzzleMove placeDigit(int row, int col, int digit) {
        return new PuzzleMove(PuzzleKind.SUDOKU, PuzzleAction.PLACE_DIGIT, row, col, digit);
    }

    public static PuzzleMove toggle(int row, int col) {
        return new PuzzleMove(PuzzleKind.LIGHTS_OUT, PuzzleAction.TOGGLE, row, col, 0);
    }
}
