package com.gtnhrts.rts.addons.research.puzzle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** Actual production tests in r2Test; rtsPureTest cannot see rtsAddons output (see handoff). */
final class PuzzleMinesweeperTest {
    @Test
    void zeroClueProvesEveryHiddenNeighbourSafeWithProof() {
        PuzzleBoard board = board(1, 3, new int[]{-1, 0, -1}, new boolean[]{false, true, false});
        PuzzleSolution result = PuzzleSolver.solve(board);
        assertEquals(PuzzleKind.MINESWEEPER, result.kind());
        assertEquals(PuzzleStatus.PROGRESS, result.status());
        assertEquals(2, result.hints().size());
        assertEquals(PuzzleHintKind.SAFE_CLICK, result.hints().get(0).kind());
        assertEquals(PuzzleMove.reveal(0, 0), result.hints().get(0).move());
        assertEquals(PuzzleMove.reveal(0, 2), result.hints().get(1).move());
        assertEquals(List.of(PuzzleMove.reveal(0, 0), PuzzleMove.reveal(0, 2)), result.moves());
        for (PuzzleHint hint : result.hints()) {
            assertEquals(PuzzleProofKind.EXACT_COMBINATION, hint.proof().kind());
            assertTrue(hint.proof().exhaustive());
            assertFalse(hint.proof().unique());
            assertTrue(hint.proof().facts().contains("component-models=1"));
            assertTrue(hint.proof().facts().contains("cell-safe-in-every-model=true"));
            assertTrue(hint.proof().facts().contains("cell-mine-in-every-model=false"));
        }
        assertTrue(result.hasProvedHints());
        assertTrue(result.autoEligible());
        assertEquals(PuzzleHintKind.SAFE_CLICK, PuzzleSolver.nextHint(board).orElseThrow().kind());
        assertTrue(result.proof().exhaustive());
        assertTrue(result.proof().facts().contains("complete-models=1"));
    }

    @Test
    void twoClueProvesBothHiddenAreMinesAndFlagsAreNotTrustedAsFacts() {
        PuzzleBoard board = board(1, 3, new int[]{-1, 2, -1}, new boolean[]{false, true, false});
        PuzzleSolution result = PuzzleSolver.solve(board);
        assertEquals(PuzzleStatus.PROGRESS, result.status());
        assertEquals(2, result.hints().size());
        assertEquals(PuzzleHintKind.MINE_FLAG, result.hints().get(0).kind());
        assertEquals(PuzzleMove.flag(0, 0), result.hints().get(0).move());
        assertEquals(PuzzleMove.flag(0, 2), result.hints().get(1).move());
        for (PuzzleHint hint : result.hints()) {
            assertTrue(hint.proof().facts().contains("cell-mine-in-every-model=true"));
        }

        // A pre-existing player flag is only visible state, not a trusted mine assertion.
        PuzzleBoard oneFlagged = board(1, 3, new int[]{-1, 0, -1}, new boolean[]{false, true, false},
                new boolean[]{true, false, false});
        PuzzleSolution safe = PuzzleSolver.solve(oneFlagged);
        assertEquals(PuzzleStatus.PROGRESS, safe.status());
        assertEquals(1, safe.hints().size(), "already flagged cell is not auto-clicked; unflagged safe cell is shown");
        assertEquals(PuzzleMove.reveal(0, 2), safe.hints().get(0).move());
        assertTrue(safe.hints().get(0).proof().facts().contains("cell-safe-in-every-model=true"));
    }

    @Test
    void oneMineAmongTwoUnknownCellsHasNoSafeHintAndIsAmbiguous() {
        PuzzleBoard board = board(1, 3, new int[]{-1, 1, -1}, new boolean[]{false, true, false});
        PuzzleSolution result = PuzzleSolver.solve(board);
        assertEquals(PuzzleStatus.AMBIGUOUS, result.status());
        assertTrue(result.hints().isEmpty());
        assertTrue(result.moves().isEmpty());
        assertFalse(result.hasProvedHints());
        assertFalse(result.autoEligible());
        assertTrue(PuzzleSolver.nextHint(board).isEmpty());
        assertTrue(result.reason().contains("no-cell-has-same-state"));
    }

    @Test
    void fullyHiddenUnconstrainedBoardAndContradictoryCluesAreDifferentOutcomes() {
        PuzzleBoard open = board(2, 2, new int[]{-1, -1, -1, -1},
                new boolean[]{false, false, false, false});
        PuzzleSolution noClue = PuzzleSolver.solve(open);
        assertEquals(PuzzleStatus.AMBIGUOUS, noClue.status());
        assertTrue(noClue.hints().isEmpty());

        PuzzleBoard contradiction = board(1, 2, new int[]{-1, 2}, new boolean[]{false, true});
        PuzzleSolution impossible = PuzzleSolver.solve(contradiction);
        assertEquals(PuzzleStatus.NO_SOLUTION, impossible.status());
        assertTrue(impossible.hints().isEmpty());
        assertEquals(PuzzleProofKind.NEIGHBOR_CONSTRAINT, impossible.proof().kind());
        assertTrue(impossible.proof().facts().contains("no-valid-assignment"));
        assertTrue(PuzzleSolver.nextHint(contradiction).isEmpty());

        PuzzleBoard allVisible = board(1, 2, new int[]{0, 0}, new boolean[]{true, true});
        PuzzleSolution complete = PuzzleSolver.solve(allVisible);
        assertEquals(PuzzleStatus.SOLVED, complete.status());
        assertTrue(complete.hints().isEmpty());
        assertEquals(PuzzleProofKind.RULE_VALIDATION, complete.proof().kind());
    }

    @Test
    void invalidRulesOrFormatIsUnsupportedAndBudgetOrCancellationIsUnresolvedNeverNoSolution() {
        PuzzleBoard valid = board(1, 3, new int[]{-1, 0, -1}, new boolean[]{false, true, false});
        PuzzleBoard badRules = new PuzzleBoard(PuzzleKind.MINESWEEPER, 1, 3, 2, valid.cells());
        assertEquals(PuzzleStatus.UNSUPPORTED, PuzzleSolver.solve(badRules).status());
        PuzzleCell[] cells = valid.cells().toArray(PuzzleCell[]::new);
        cells[1] = new PuzzleCell(0, 1, 9, true, false);
        PuzzleBoard badClue = new PuzzleBoard(PuzzleKind.MINESWEEPER, 1, 3, 1, List.of(cells));
        assertEquals(PuzzleStatus.UNSUPPORTED, PuzzleSolver.solve(badClue).status());

        PuzzleSolution smallNodes = PuzzleSolver.solve(valid, PuzzleBudget.of(9, 1, 64));
        assertEquals(PuzzleStatus.UNRESOLVED, smallNodes.status());
        assertTrue(smallNodes.hints().isEmpty());
        // A single-model component requires exactly one model, so branch cap 1 is sufficient.
        assertEquals(PuzzleStatus.PROGRESS, PuzzleSolver.solve(valid, PuzzleBudget.of(9, 100, 1)).status());
        PuzzleBoard multi = board(1, 3, new int[]{-1, 1, -1}, new boolean[]{false, true, false});
        assertEquals(PuzzleStatus.UNRESOLVED, PuzzleSolver.solve(multi, PuzzleBudget.of(9, 100, 1)).status());
        assertEquals(PuzzleStatus.UNRESOLVED, PuzzleSolver.solve(valid, PuzzleBudget.of(2, 100, 64)).status());
        AtomicBoolean cancel = new AtomicBoolean(false);
        cancel.set(true);
        assertEquals(PuzzleStatus.UNRESOLVED, PuzzleSolver.solve(valid,
                PuzzleBudget.defaults().withCancellation(cancel::get)).status());
        assertEquals(PuzzleStatus.UNRESOLVED, PuzzleSolver.solve(valid,
                PuzzleBudget.defaults().withDeadlineNanos(1L)).status());
    }

    @Test
    void solverUsesOnlyExplicitVisibleCellsAndSupportsNonSquareBoards() {
        // 2x2 with a single visible zero and three hidden: all three hidden are proved safe.
        PuzzleBoard board = board(2, 2, new int[]{0, -1, -1, -1},
                new boolean[]{true, false, false, false});
        PuzzleSolution result = PuzzleSolver.solve(board);
        assertEquals(PuzzleStatus.PROGRESS, result.status());
        assertEquals(3, result.hints().size());
        assertEquals(List.of(PuzzleMove.reveal(0, 1), PuzzleMove.reveal(1, 0), PuzzleMove.reveal(1, 1)),
                result.moves());
        assertTrue(result.hints().stream().allMatch(h -> h.proof().facts().contains("component-models=1")));
    }

    private static PuzzleBoard board(int rows, int cols, int[] values, boolean[] visible) {
        return board(rows, cols, values, visible, new boolean[values.length]);
    }

    private static PuzzleBoard board(int rows, int cols, int[] values, boolean[] visible, boolean[] flagged) {
        assertEquals(rows * cols, values.length);
        return PuzzleBoard.minesweeper(rows, cols, values, visible, flagged);
    }
}
