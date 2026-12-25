package com.gtnhrts.rts.addons.research.puzzle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

final class PuzzleSudokuTest {
    static final String UNIQUE_PUZZLE =
            "530070000" + "600195000" + "098000060" + "800060003" + "400803001"
            + "700020006" + "060000280" + "000419005" + "000080079";
    static final String UNIQUE_SOLUTION =
            "534678912" + "672195348" + "198342567" + "859761423" + "426853791"
            + "713924856" + "961537284" + "287419635" + "345286179";
    static final String SEARCH_PUZZLE =
            "800000000" + "003600000" + "070090200" + "050007000" + "000045700"
            + "000100030" + "001000068" + "008500010" + "090000400";

    @Test
    void uniquePuzzleReturnsProvedCompleteMovesAndAllProofsAreExhaustive() {
        PuzzleBoard board = PuzzleBoard.sudoku(digits(UNIQUE_PUZZLE));
        PuzzleSolution result = PuzzleSolver.solve(board);
        assertEquals(PuzzleKind.SUDOKU, result.kind());
        assertEquals(PuzzleStatus.SOLVED, result.status());
        int blanks = 0;
        for (char ch : UNIQUE_PUZZLE.toCharArray()) if (ch == '0') blanks++;
        assertEquals(blanks, result.hints().size());
        assertEquals(blanks, result.moves().size());
        assertTrue(result.hasProvedHints());
        assertTrue(result.autoEligible());
        assertTrue(result.proof().exhaustive());
        assertTrue(result.proof().unique());
        assertTrue(result.proof().facts().contains("unique-completion=true")
                || result.proof().facts().contains("solved-by-logic=true"));
        String solved = UNIQUE_PUZZLE;
        for (int i = 0; i < result.hints().size(); i++) {
            PuzzleHint hint = result.hints().get(i);
            PuzzleMove move = hint.move();
            assertEquals(PuzzleHintKind.DIGIT_PLACE, hint.kind());
            assertEquals(PuzzleAction.PLACE_DIGIT, move.action());
            assertEquals(PuzzleKind.SUDOKU, move.kind());
            assertTrue(hint.proof().exhaustive());
            assertTrue(hint.proof().facts().size() >= 2);
            assertTrue(hint.proof().kind() == PuzzleProofKind.NAKED_SINGLE
                    || hint.proof().kind() == PuzzleProofKind.HIDDEN_SINGLE
                    || hint.proof().kind() == PuzzleProofKind.BRANCH_COVERAGE);
            int index = move.row() * 9 + move.col();
            assertEquals('0', solved.charAt(index), "hint targets an initially empty cell once");
            solved = solved.substring(0, index) + (char) ('0' + move.digit()) + solved.substring(index + 1);
            assertEquals(UNIQUE_SOLUTION.charAt(index), solved.charAt(index), "hint digit equals proven solution");
        }
        assertEquals(UNIQUE_SOLUTION, solved);
        assertEquals(PuzzleHintKind.DIGIT_PLACE, PuzzleSolver.nextHint(board).orElseThrow().kind());
        assertTrue(result.proof().facts().contains("complete-space-covered=true")
                || result.proof().facts().contains("solved-by-logic=true"));
    }

    @Test
    void solvedBoardNeedsNoMovesAndDuplicateGivenIsNoSolution() {
        PuzzleBoard solved = PuzzleBoard.sudoku(digits(UNIQUE_SOLUTION));
        PuzzleSolution done = PuzzleSolver.solve(solved);
        assertEquals(PuzzleStatus.SOLVED, done.status());
        assertTrue(done.hints().isEmpty());
        assertTrue(done.moves().isEmpty());
        assertTrue(done.proof().exhaustive());
        assertTrue(done.proof().unique());
        assertFalse(done.autoEligible());

        int[] conflict = digits(UNIQUE_SOLUTION);
        conflict[0] = 5;
        conflict[1] = 5;
        PuzzleSolution impossible = PuzzleSolver.solve(PuzzleBoard.sudoku(conflict));
        assertEquals(PuzzleStatus.NO_SOLUTION, impossible.status());
        assertTrue(impossible.hints().isEmpty());
        assertFalse(impossible.autoEligible());
        assertTrue(impossible.proof().facts().contains("given-conflict=true"));
    }

    @Test
    void emptyGridHasMultipleCompletionsAndNeverFabricatesUniqueAnswer() {
        PuzzleSolution multiple = PuzzleSolver.solve(PuzzleBoard.sudoku(new int[81]));
        assertEquals(PuzzleStatus.AMBIGUOUS, multiple.status());
        assertTrue(multiple.hints().isEmpty());
        assertTrue(multiple.moves().isEmpty());
        assertFalse(multiple.hasProvedHints());
        assertTrue(multiple.proof().facts().contains("complete-assignments-found=2"));
        assertTrue(multiple.proof().facts().contains("proof-limit=2"));
        assertFalse(multiple.proof().unique());
        assertFalse(multiple.proof().exhaustive(), "stops at second completion, does not claim full count");
        assertTrue(PuzzleSolver.nextHint(PuzzleBoard.sudoku(new int[81])).isEmpty());
    }

    @Test
    void wrongSizeHiddenFlaggedOrOutOfRangeValuesAreUnsupported() {
        PuzzleBoard wrongSize = new PuzzleBoard(PuzzleKind.SUDOKU, 4, 4, 1,
                List.of(new PuzzleCell(0, 0, 0, true, false), new PuzzleCell(0, 1, 0, true, false),
                        new PuzzleCell(0, 2, 0, true, false), new PuzzleCell(0, 3, 0, true, false),
                        new PuzzleCell(1, 0, 0, true, false), new PuzzleCell(1, 1, 0, true, false),
                        new PuzzleCell(1, 2, 0, true, false), new PuzzleCell(1, 3, 0, true, false),
                        new PuzzleCell(2, 0, 0, true, false), new PuzzleCell(2, 1, 0, true, false),
                        new PuzzleCell(2, 2, 0, true, false), new PuzzleCell(2, 3, 0, true, false),
                        new PuzzleCell(3, 0, 0, true, false), new PuzzleCell(3, 1, 0, true, false),
                        new PuzzleCell(3, 2, 0, true, false), new PuzzleCell(3, 3, 0, true, false)));
        assertEquals(PuzzleStatus.UNSUPPORTED, PuzzleSolver.solve(wrongSize).status());
        PuzzleBoard badRules = new PuzzleBoard(PuzzleKind.SUDOKU, 9, 9, 2,
                PuzzleBoard.sudoku(new int[81]).cells());
        assertEquals(PuzzleStatus.UNSUPPORTED, PuzzleSolver.solve(badRules).status());

        int[] hidden = new int[81];
        PuzzleCell[] cells = PuzzleBoard.sudoku(hidden).cells().toArray(PuzzleCell[]::new);
        cells[0] = PuzzleCell.hiddenMine(0, 0, false);
        assertEquals(PuzzleStatus.UNSUPPORTED, PuzzleSolver.solve(
                new PuzzleBoard(PuzzleKind.SUDOKU, 9, 9, 1, List.of(cells))).status());
        cells[0] = new PuzzleCell(0, 0, 0, true, true);
        assertEquals(PuzzleStatus.UNSUPPORTED, PuzzleSolver.solve(
                new PuzzleBoard(PuzzleKind.SUDOKU, 9, 9, 1, List.of(cells))).status());
        cells[0] = new PuzzleCell(0, 0, 10, true, false);
        assertEquals(PuzzleStatus.UNSUPPORTED, PuzzleSolver.solve(
                new PuzzleBoard(PuzzleKind.SUDOKU, 9, 9, 1, List.of(cells))).status());
    }

    @Test
    void searchBudgetCancellationDeadlineAreUnresolvedNotNoSolution() {
        PuzzleBoard puzzle = PuzzleBoard.sudoku(digits(UNIQUE_PUZZLE));
        PuzzleBoard requiresSearch = PuzzleBoard.sudoku(new int[81]);
        PuzzleSolution tinyNodes = PuzzleSolver.solve(requiresSearch, PuzzleBudget.of(81, 1, 64));
        assertEquals(PuzzleStatus.UNRESOLVED, tinyNodes.status());
        assertTrue(tinyNodes.hints().isEmpty());
        assertTrue(tinyNodes.proof() == null);
        AtomicBoolean cancel = new AtomicBoolean(true);
        assertEquals(PuzzleStatus.UNRESOLVED, PuzzleSolver.solve(puzzle,
                PuzzleBudget.defaults().withCancellation(cancel::get)).status());
        assertEquals(PuzzleStatus.UNRESOLVED, PuzzleSolver.solve(puzzle,
                PuzzleBudget.defaults().withDeadlineNanos(1L)).status());
        assertEquals(PuzzleStatus.UNRESOLVED, PuzzleSolver.solve(puzzle, PuzzleBudget.of(80, 200_000, 64)).status());
    }

    @Test
    void oneBlankUniqueSolvedLogicallyWithReasonFacts() {
        int[] oneBlank = digits(UNIQUE_SOLUTION);
        int blank = 0;
        oneBlank[blank] = 0;
        PuzzleSolution result = PuzzleSolver.solve(PuzzleBoard.sudoku(oneBlank));
        assertEquals(PuzzleStatus.SOLVED, result.status());
        assertEquals(1, result.hints().size());
        PuzzleHint hint = result.hints().get(0);
        assertEquals(PuzzleMove.placeDigit(0, 0, 5), hint.move());
        assertEquals(PuzzleProofKind.NAKED_SINGLE, hint.proof().kind());
        assertTrue(hint.proof().exhaustive() && hint.proof().unique());
        assertTrue(hint.proof().facts().stream().anyMatch(f -> f.startsWith("candidate-mask=")));
        assertTrue(result.proof().facts().contains("solved-by-logic=true"));
    }

    @Test
    void uniquePuzzleOutsideSinglePropagationIsSolvedByExhaustiveBranchCoverage() {
        PuzzleBoard board = PuzzleBoard.sudoku(digits(SEARCH_PUZZLE));
        PuzzleSolution result = PuzzleSolver.solve(board);
        assertEquals(PuzzleStatus.SOLVED, result.status());
        assertEquals(PuzzleProofKind.BRANCH_COVERAGE, result.proof().kind(),
                "this fixture requires search after deterministic single propagation");
        assertTrue(result.proof().exhaustive());
        assertTrue(result.proof().unique());
        assertTrue(result.proof().facts().contains("unique-completion=true"));
        assertTrue(result.proof().facts().contains("complete-space-covered=true"));
        int blanks = 0;
        for (char ch : SEARCH_PUZZLE.toCharArray()) if (ch == '0') blanks++;
        assertEquals(blanks, result.hints().size());
        int[] values = digits(SEARCH_PUZZLE);
        boolean branchProofSeen = false;
        for (int i = 0; i < result.hints().size(); i++) {
            PuzzleHint hint = result.hints().get(i);
            PuzzleMove move = hint.move();
            assertTrue(hint.proof().exhaustive() && hint.proof().unique());
            if (hint.proof().kind() == PuzzleProofKind.BRANCH_COVERAGE) {
                branchProofSeen = true;
                assertTrue(hint.proof().facts().contains("unique-completion=true"));
            } else {
                assertTrue(hint.proof().kind() == PuzzleProofKind.NAKED_SINGLE
                        || hint.proof().kind() == PuzzleProofKind.HIDDEN_SINGLE);
            }
            int index = move.row() * 9 + move.col();
            assertEquals(0, values[index]);
            values[index] = move.digit();
        }
        assertTrue(branchProofSeen, "at least one placement depends on exhaustive unique-completion search");
        // Validate the completed units directly from the solved value array.
        for (int unit = 0; unit < 27; unit++) {
            int mask = 0;
            for (int pos = 0; pos < 9; pos++) {
                int index = unitIndex(unit, pos);
                assertTrue(values[index] >= 1 && values[index] <= 9);
                int bit = 1 << values[index];
                assertTrue((mask & bit) == 0, "no duplicate digit in unit " + unit);
                mask |= bit;
            }
            assertEquals(0x3FE, mask);
        }
    }

    private static int unitIndex(int unit, int pos) {
        if (unit < 9) return unit * 9 + pos;
        if (unit < 18) return pos * 9 + (unit - 9);
        int baseBox = unit - 18;
        int startRow = (baseBox / 3) * 3;
        int startCol = (baseBox % 3) * 3;
        return (startRow + pos / 3) * 9 + startCol + pos % 3;
    }

    static int[] digits(String rows) {
        assertEquals(81, rows.length());
        int[] out = new int[81];
        for (int i = 0; i < 81; i++) out[i] = rows.charAt(i) - '0';
        return out;
    }
}
