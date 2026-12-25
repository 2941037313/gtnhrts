package com.gtnhrts.rts.addons.research.puzzle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class PuzzleAutoExecutorTest {
    @Test
    void disabledResearchDoesNotReadConfirmOrInteractAndDefaultsOff() {
        MutableScreen screen = new MutableScreen(readback(PuzzleBoard.sudoku(nearSolved()), "w", 1, 1));
        AtomicInteger confirmations = new AtomicInteger();
        AtomicInteger interactions = new AtomicInteger();
        PuzzleService service = new PuzzleService(screen, false);
        assertFalse(PuzzleService.DEFAULT_ENABLED);
        assertFalse(service.enabled());
        assertEquals(PuzzleService.State.DISABLED, service.state());
        assertTrue(service.solveCurrent(PuzzleBudget.defaults()).isEmpty());
        PuzzleAutoResult stopped = service.autoExecute(move -> {
            interactions.incrementAndGet();
            return true;
        }, (board, hint) -> {
            confirmations.incrementAndGet();
            return true;
        }, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.NO_PROOF, stopped.reason());
        assertEquals(0, stopped.performedSteps());
        assertEquals(0, screen.reads.get());
        assertEquals(0, confirmations.get());
        assertEquals(0, interactions.get());

        PuzzleService fallback = new PuzzleService(screen);
        assertFalse(fallback.enabled(), "constructor default is research off");
        assertEquals(PuzzleService.State.DISABLED, fallback.state());
        assertEquals(0, screen.reads.get());

        PuzzleService enabled = new PuzzleService(screen, true);
        assertEquals(PuzzleService.State.READY, enabled.state());
        assertEquals(1, screen.reads.get());
        PuzzleSolution solved = enabled.solveCurrent(PuzzleBudget.defaults()).orElseThrow();
        assertEquals(PuzzleStatus.SOLVED, solved.status());
        assertEquals(2, screen.reads.get(), "solveCurrent always takes a fresh visible read");
    }

    @Test
    void sudokuAutoExecutesProvedDigitsOneByOneRereadsEachTimeAndCompletes() {
        PuzzleBoard start = PuzzleBoard.sudoku(nearSolved());
        MutableScreen screen = new MutableScreen(readback(start, "sudoku-window", 3, 7));
        List<PuzzleHint> confirmed = new ArrayList<>();
        List<PuzzleMove> performed = new ArrayList<>();
        PuzzleAutoResult result = PuzzleAutoExecutor.execute(screen, move -> {
            performed.add(move);
            assertEquals(PuzzleKind.SUDOKU, move.kind());
            screen.current = readback(placeDigit(screen.current.board(), move), "sudoku-window", 3, 7);
            return true;
        }, (board, hint) -> {
            assertTrue(hint.proof().exhaustive());
            assertTrue(hint.proof().unique());
            assertEquals(PuzzleHintKind.DIGIT_PLACE, hint.kind());
            confirmed.add(hint);
            return true;
        }, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.COMPLETED, result.reason());
        assertEquals(2, result.performedSteps());
        assertEquals(2, confirmed.size());
        assertEquals(List.of(PuzzleMove.placeDigit(0, 0, 5), PuzzleMove.placeDigit(0, 1, 3)), performed);
        assertEquals(performed, result.performedMoves());
        assertEquals(3, screen.reads.get(), "initial read + fresh readback after each of two steps");
        assertEquals(PuzzleStatus.SOLVED, PuzzleSolver.solve(result.finalBoard()).status());
        assertTrue(result.completed());
    }

    @Test
    void minesweeperAutoExecutesOnlyProvedSafeClicksUntilBoardAmbiguousOrSolved() {
        PuzzleBoard start = PuzzleBoard.minesweeper(1, 3, new int[]{-1, 0, -1},
                new boolean[]{false, true, false}, new boolean[3]);
        MutableScreen screen = new MutableScreen(readback(start, "mine-window", 1, 2));
        List<PuzzleHint> confirmed = new ArrayList<>();
        List<PuzzleMove> performed = new ArrayList<>();
        PuzzleAutoResult result = PuzzleAutoExecutor.execute(screen, move -> {
            performed.add(move);
            assertEquals(PuzzleAction.REVEAL, move.action());
            PuzzleBoard before = screen.current.board();
            int index = move.row() * before.cols() + move.col();
            PuzzleCell cell = before.cell(index);
            assertFalse(cell.visible());
            assertFalse(cell.flagged());
            List<PuzzleCell> cells = new ArrayList<>(before.cells());
            cells.set(index, cell.revealed(0));
            screen.current = readback(new PuzzleBoard(before.kind(), before.rows(), before.cols(),
                    before.rulesetVersion(), cells), "mine-window", 1, 2);
            return true;
        }, (board, hint) -> {
            assertEquals(PuzzleHintKind.SAFE_CLICK, hint.kind());
            assertEquals(PuzzleProofKind.EXACT_COMBINATION, hint.proof().kind());
            assertTrue(hint.proof().exhaustive());
            assertTrue(hint.proof().facts().contains("cell-safe-in-every-model=true"));
            confirmed.add(hint);
            return true;
        }, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.COMPLETED, result.reason());
        assertEquals(2, result.performedSteps());
        assertEquals(List.of(PuzzleMove.reveal(0, 0), PuzzleMove.reveal(0, 2)), performed);
        assertEquals(2, confirmed.size());
        assertEquals(3, screen.reads.get());
        assertTrue(result.finalBoard().allVisible());
    }

    @Test
    void noBoardAmbiguousMinesweeperAndAmbiguousLightsOutHaveNoProofAndNoInteraction() {
        AtomicInteger interactions = new AtomicInteger();
        AtomicInteger confirmations = new AtomicInteger();
        PuzzleInteractionPort forbidden = move -> {
            interactions.incrementAndGet();
            return true;
        };
        PuzzleConfirmation approve = (board, hint) -> {
            confirmations.incrementAndGet();
            return true;
        };
        MutableScreen empty = new MutableScreen(null);
        assertEquals(PuzzleAutoStopReason.NO_BOARD,
                PuzzleAutoExecutor.execute(empty, forbidden, approve, PuzzleBudget.defaults()).reason());
        assertEquals(0, interactions.get());
        assertEquals(0, confirmations.get());

        PuzzleBoard ambiguousMine = PuzzleBoard.minesweeper(1, 3, new int[]{-1, 1, -1},
                new boolean[]{false, true, false}, new boolean[3]);
        MutableScreen mine = new MutableScreen(readback(ambiguousMine, "w", 1, 1));
        PuzzleAutoResult noMine = PuzzleAutoExecutor.execute(mine, forbidden, approve, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.NO_PROOF, noMine.reason());
        assertEquals(PuzzleStatus.AMBIGUOUS, noMine.lastSolution().status());
        assertEquals(0, noMine.performedSteps());
        assertEquals(0, interactions.get());
        assertEquals(0, confirmations.get());

        PuzzleBoard ambiguousLights = PuzzleBoard.lightsOut(1, 2, new int[]{1, 1});
        MutableScreen lights = new MutableScreen(readback(ambiguousLights, "w", 1, 1));
        PuzzleAutoResult noLight = PuzzleAutoExecutor.execute(lights, forbidden, approve, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.NO_PROOF, noLight.reason());
        assertEquals(PuzzleStatus.AMBIGUOUS, noLight.lastSolution().status());
        assertFalse(noLight.lastSolution().moves().isEmpty(), "optional witness exists but is not auto-executed");
        assertEquals(0, interactions.get());
        assertEquals(0, confirmations.get());
        assertEquals(1, lights.reads.get());
    }

    @Test
    void uniqueLightsOutTogglesOnlyOnceAndStopsWhenSolved() {
        PuzzleBoard start = PuzzleBoard.lightsOut(1, 3, new int[]{1, 1, 1});
        MutableScreen screen = new MutableScreen(readback(start, "light-window", 2, 1));
        AtomicInteger confirmations = new AtomicInteger();
        PuzzleAutoResult result = PuzzleAutoExecutor.execute(screen, move -> {
            assertEquals(PuzzleMove.toggle(0, 1), move);
            screen.current = readback(toggle(screen.current.board(), move), "light-window", 2, 1);
            return true;
        }, (board, hint) -> {
            confirmations.incrementAndGet();
            assertTrue(hint.proof().unique());
            assertEquals(PuzzleProofKind.GF2_GAUSSIAN_ELIMINATION, hint.proof().kind());
            return true;
        }, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.COMPLETED, result.reason());
        assertEquals(1, result.performedSteps());
        assertEquals(1, confirmations.get());
        assertEquals(2, screen.reads.get());
        for (int light : values(result.finalBoard())) assertEquals(0, light);
    }

    @Test
    void declinedConfirmationOrRejectedInteractionPerformsNothing() {
        MutableScreen screen = new MutableScreen(readback(PuzzleBoard.sudoku(nearSolved()), "w", 1, 1));
        AtomicInteger interactions = new AtomicInteger();
        PuzzleAutoResult declined = PuzzleAutoExecutor.execute(screen, move -> {
            interactions.incrementAndGet();
            return true;
        }, (board, hint) -> false, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.NOT_CONFIRMED, declined.reason());
        assertEquals(0, declined.performedSteps());
        assertEquals(0, interactions.get());
        assertEquals(1, screen.reads.get());

        MutableScreen rejectedScreen = new MutableScreen(readback(PuzzleBoard.sudoku(nearSolved()), "w", 1, 1));
        PuzzleAutoResult rejected = PuzzleAutoExecutor.execute(rejectedScreen, move -> false,
                (board, hint) -> true, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.INTERACTION_REJECTED, rejected.reason());
        assertEquals(0, rejected.performedSteps());
        assertEquals(1, rejectedScreen.reads.get());
        assertEquals(PuzzleStatus.SOLVED, PuzzleSolver.solve(rejectedScreen.current.board()).status());

        MutableScreen cancelledScreen = new MutableScreen(readback(PuzzleBoard.sudoku(nearSolved()), "w", 1, 1));
        PuzzleAutoResult cancelled = PuzzleAutoExecutor.execute(cancelledScreen, move -> {
            interactions.incrementAndGet();
            return true;
        }, (board, hint) -> true, PuzzleBudget.defaults().withCancellation(() -> true));
        assertEquals(PuzzleAutoStopReason.NO_PROOF, cancelled.reason());
        assertEquals(0, cancelled.performedSteps());
        assertEquals(1, cancelledScreen.reads.get());
        assertEquals(0, interactions.get());
    }

    @Test
    void unchangedOrInconsistentBoardStopsWithoutRetryOrSuccess() {
        PuzzleBoard start = PuzzleBoard.sudoku(nearSolved());
        MutableScreen unchanged = new MutableScreen(readback(start, "w", 1, 1));
        AtomicInteger calls = new AtomicInteger();
        PuzzleAutoResult same = PuzzleAutoExecutor.execute(unchanged, move -> {
            calls.incrementAndGet();
            return true; // fake interaction silently does nothing
        }, (board, hint) -> true, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.BOARD_UNCHANGED, same.reason());
        assertEquals(0, same.performedSteps());
        assertEquals(1, calls.get(), "unchanged board is not treated as success and step is not replayed");
        assertEquals(2, unchanged.reads.get(), "initial read plus one readback");

        MutableScreen wrong = new MutableScreen(readback(start, "w", 1, 1));
        PuzzleAutoResult inconsistent = PuzzleAutoExecutor.execute(wrong, move -> {
            PuzzleMove wrongDigit = PuzzleMove.placeDigit(move.row(), move.col(), move.digit() == 9 ? 8 : move.digit() + 1);
            wrong.current = readback(placeDigit(wrong.current.board(), wrongDigit), "w", 1, 1);
            return true;
        }, (board, hint) -> true, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.BOARD_INCONSISTENT, inconsistent.reason());
        assertEquals(0, inconsistent.performedSteps());
        assertFalse(inconsistent.finalBoard().equals(start));
        assertEquals(2, wrong.reads.get());
    }

    @Test
    void playerOrWindowChangeAndWindowCloseStopAfterActionWithoutCountingStep() {
        PuzzleBoard start = PuzzleBoard.sudoku(nearSolved());
        MutableScreen playerChanged = new MutableScreen(readback(start, "w", 1, 1));
        PuzzleAutoResult player = PuzzleAutoExecutor.execute(playerChanged, move -> {
            playerChanged.current = readback(placeDigit(start, move), "w", 1, 2);
            return true;
        }, (board, hint) -> true, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.PLAYER_OR_WINDOW_CHANGED, player.reason());
        assertEquals(0, player.performedSteps());
        assertEquals(1, playerChanged.reads.get() - 1);

        MutableScreen windowChanged = new MutableScreen(readback(start, "w1", 1, 1));
        PuzzleAutoResult window = PuzzleAutoExecutor.execute(windowChanged, move -> {
            windowChanged.current = readback(placeDigit(start, move), "w2", 1, 1);
            return true;
        }, (board, hint) -> true, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.PLAYER_OR_WINDOW_CHANGED, window.reason());
        assertEquals(0, window.performedSteps());

        MutableScreen closed = new MutableScreen(readback(start, "w", 1, 1));
        PuzzleAutoResult windowClosed = PuzzleAutoExecutor.execute(closed, move -> {
            closed.current = null;
            return true;
        }, (board, hint) -> true, PuzzleBudget.defaults());
        assertEquals(PuzzleAutoStopReason.WINDOW_CLOSED, windowClosed.reason());
        assertEquals(0, windowClosed.performedSteps());
        assertEquals(start, windowClosed.finalBoard(), "closed-window result keeps only the pre-action board");
    }

    private static PuzzleReadback readback(PuzzleBoard board, String windowId, long windowGen, long playerGen) {
        return new PuzzleReadback(board, windowId, windowGen, playerGen);
    }

    private static int[] nearSolved() {
        int[] values = PuzzleSudokuTest.digits(PuzzleSudokuTest.UNIQUE_SOLUTION);
        values[0] = 0;
        values[1] = 0;
        return values;
    }

    private static PuzzleBoard placeDigit(PuzzleBoard board, PuzzleMove move) {
        int[] values = new int[81];
        for (int i = 0; i < 81; i++) values[i] = board.cell(i).value();
        values[move.row() * 9 + move.col()] = move.digit();
        return PuzzleBoard.sudoku(values);
    }

    private static PuzzleBoard toggle(PuzzleBoard board, PuzzleMove move) {
        int rows = board.rows();
        int cols = board.cols();
        int[] values = new int[rows * cols];
        for (int i = 0; i < values.length; i++) values[i] = board.cell(i).value();
        int[][] around = {{0, 0}, {-1, 0}, {1, 0}, {0, -1}, {0, 1}};
        for (int[] d : around) {
            int r = move.row() + d[0];
            int c = move.col() + d[1];
            if (r >= 0 && r < rows && c >= 0 && c < cols) values[r * cols + c] ^= 1;
        }
        return PuzzleBoard.lightsOut(rows, cols, values);
    }

    private static int[] values(PuzzleBoard board) {
        int[] values = new int[board.cells().size()];
        for (int i = 0; i < values.length; i++) values[i] = board.cell(i).value();
        return values;
    }

    private static final class MutableScreen implements PuzzleBoardReader {
        PuzzleReadback current;
        final AtomicInteger reads = new AtomicInteger();

        MutableScreen(PuzzleReadback initial) {
            this.current = initial;
        }

        @Override
        public Optional<PuzzleReadback> readCurrentBoard() {
            reads.incrementAndGet();
            return Optional.ofNullable(current);
        }
    }
}
