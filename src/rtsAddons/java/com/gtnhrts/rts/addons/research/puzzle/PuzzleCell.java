package com.gtnhrts.rts.addons.research.puzzle;

/**
 * Explicit visible cell state only. Hidden Minesweeper cells carry no mine value; hidden content
 * is never represented or inferred. For Sudoku/Lights Out every cell must be visible.
 */
public record PuzzleCell(int row, int col, int value, boolean visible, boolean flagged) {
    public PuzzleCell {
        if (row < 0 || col < 0) throw new IllegalArgumentException("row/col must be >= 0");
        if (value < -1) throw new IllegalArgumentException("value must be >= -1");
        if (!visible && value != -1) {
            throw new IllegalArgumentException("hidden cell must not carry a value");
        }
    }

    public static PuzzleCell hiddenMine(int row, int col, boolean flagged) {
        return new PuzzleCell(row, col, -1, false, flagged);
    }

    public static PuzzleCell clue(int row, int col, int adjacentMines) {
        return new PuzzleCell(row, col, adjacentMines, true, false);
    }

    public PuzzleCell revealed(int visibleValue) {
        return new PuzzleCell(row, col, visibleValue, true, false);
    }

    public PuzzleCell withFlag(boolean nextFlagged) {
        return new PuzzleCell(row, col, value, visible, nextFlagged);
    }
}
