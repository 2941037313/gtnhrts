package com.gtnhrts.rts.addons.research.puzzle;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Immutable row-major explicit board; no game memory, files or hidden contents are read. */
public record PuzzleBoard(PuzzleKind kind, int rows, int cols, int rulesetVersion, List<PuzzleCell> cells) {
    public static final int STANDARD_RULESET = 1;
    public static final int MAX_SUPPORTED_CELLS = 4096;

    public PuzzleBoard {
        Objects.requireNonNull(kind, "kind");
        if (rows < 1 || cols < 1 || (long) rows * cols > MAX_SUPPORTED_CELLS) {
            throw new IllegalArgumentException("invalid puzzle dimensions");
        }
        if (rulesetVersion < 0) throw new IllegalArgumentException("rulesetVersion must be >= 0");
        Objects.requireNonNull(cells, "cells");
        if (cells.size() != rows * cols) throw new IllegalArgumentException("cells must be row-major rows*cols");
        List<PuzzleCell> copy = new ArrayList<>(cells.size());
        for (int i = 0; i < cells.size(); i++) {
            PuzzleCell cell = Objects.requireNonNull(cells.get(i), "cell");
            if (cell.row() != i / cols || cell.col() != i % cols) {
                throw new IllegalArgumentException("cells must be row-major at their row/col");
            }
            copy.add(cell);
        }
        cells = List.copyOf(copy);
    }

    public PuzzleCell cell(int row, int col) {
        if (row < 0 || row >= rows || col < 0 || col >= cols) {
            throw new IllegalArgumentException("cell out of bounds");
        }
        return cells.get(row * cols + col);
    }

    public PuzzleCell cell(int index) {
        if (index < 0 || index >= cells.size()) throw new IllegalArgumentException("cell index out of bounds");
        return cells.get(index);
    }

    public int visibleCount() {
        int count = 0;
        for (PuzzleCell c : cells) if (c.visible()) count++;
        return count;
    }

    public boolean allVisible() {
        return visibleCount() == cells.size();
    }

    public static PuzzleBoard minesweeper(int rows, int cols, int[] values, boolean[] visible, boolean[] flagged) {
        Objects.requireNonNull(values, "values");
        Objects.requireNonNull(visible, "visible");
        Objects.requireNonNull(flagged, "flagged");
        if (values.length != rows * cols || visible.length != values.length || flagged.length != values.length) {
            throw new IllegalArgumentException("mine arrays must be rows*cols");
        }
        List<PuzzleCell> cells = new ArrayList<>(values.length);
        for (int i = 0; i < values.length; i++) {
            cells.add(new PuzzleCell(i / cols, i % cols, visible[i] ? values[i] : -1, visible[i], flagged[i]));
        }
        return new PuzzleBoard(PuzzleKind.MINESWEEPER, rows, cols, STANDARD_RULESET, cells);
    }

    public static PuzzleBoard sudoku(int[] values) {
        Objects.requireNonNull(values, "values");
        if (values.length != 81) throw new IllegalArgumentException("sudoku requires 9x9");
        List<PuzzleCell> cells = new ArrayList<>(81);
        for (int i = 0; i < 81; i++) cells.add(new PuzzleCell(i / 9, i % 9, values[i], true, false));
        return new PuzzleBoard(PuzzleKind.SUDOKU, 9, 9, STANDARD_RULESET, cells);
    }

    public static PuzzleBoard lightsOut(int rows, int cols, int[] values) {
        Objects.requireNonNull(values, "values");
        if (values.length != rows * cols) throw new IllegalArgumentException("lights require rows*cols values");
        List<PuzzleCell> cells = new ArrayList<>(values.length);
        for (int i = 0; i < values.length; i++) {
            cells.add(new PuzzleCell(i / cols, i % cols, values[i], true, false));
        }
        return new PuzzleBoard(PuzzleKind.LIGHTS_OUT, rows, cols, STANDARD_RULESET, cells);
    }
}
