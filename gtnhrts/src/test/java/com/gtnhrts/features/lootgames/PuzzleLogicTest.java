package com.gtnhrts.features.lootgames;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class PuzzleLogicTest {
    @Test void sudokuUsesOnlyClues() {
        int[] puzzle = digits("530070000600195000098000060800060003400803001700020006060000280000419005000080079");
        int[] original = puzzle.clone();
        assertArrayEquals(digits("534678912672195348198342567859761423426853791713924856961537284287419635345286179"),
                SudokuSolver.solve(puzzle));
        assertArrayEquals(original, puzzle);
    }

    private static int[] digits(String text) { return text.chars().map(c -> c - '0').toArray(); }

    @Test void invalidOrUnloadedPuzzleIsNotFilled() {
        int[] puzzle = new int[81];
        assertNull(SudokuSolver.solve(puzzle));
        puzzle[0] = puzzle[10] = 5;
        assertNull(SudokuSolver.solve(puzzle));
    }

    public record Symbol(int x, int z) {
        public Symbol getPos() { return this; }
        public int getX() { return x; }
        public int getY() { return z; }
    }

    private record ShowStage(java.util.List<Symbol> sequence) {}

    @Test void canJoinDuringDisplayAndReplayIdenticalAdjacentLights() throws ReflectiveOperationException {
        var lights = new LightSequence();
        var stage = new ShowStage(java.util.List.of(new Symbol(2, 0), new Symbol(2, 0), new Symbol(0, 1)));
        lights.remember(PuzzleBoard.shownSequence(stage));
        for (int expected : new int[]{2, 2, 3}) {
            lights.clearUnlessReply("waiting_for_sequence");
            assertEquals(expected, lights.peek());
            lights.sent();
        }
        assertEquals(-1, lights.peek());
        lights.clearUnlessReply("waiting_start");
        assertEquals(0, lights.length());
        assertThrows(IllegalArgumentException.class, () -> LightSequence.cell(1, 1));
    }

    @Test void walkFavorsCenterForLightsAndGroupsNearbyMoves() {
        var origin = new BlockPos3(-6, 52, -17);
        var feet = origin.offset(-6, 1, 1);
        var center = origin.offset(1, 1, 1);
        var lights = new PuzzleController.Hints(origin, 3, new int[9]);
        assertTrue(PuzzleWalk.score(center, feet, origin, lights, 4.1)
                > PuzzleWalk.score(origin.up(), feet, origin, lights, 4.1));
        int[] cells = new int[81];
        for (int i = 0; i < 4; i++) cells[i * 9 + 5] = PuzzleController.Hints.SAFE;
        var mines = new PuzzleController.Hints(origin, 9, cells);
        var closer = origin.offset(0, 1, 1);
        var farther = origin.offset(2, 1, 1);
        assertTrue(PuzzleWalk.score(farther, feet, origin, mines, 4.1)
                > PuzzleWalk.score(closer, feet, origin, mines, 4.1));
        Arrays.fill(cells, PuzzleController.Hints.MINE);
        assertTrue(PuzzleWalk.score(farther, feet, origin, mines, 4.1)
                < PuzzleWalk.score(closer, feet, origin, mines, 4.1));
    }

    @Test void mineSolverProvesSafeCellsAndMines() {
        var result = MineSolver.analyze(new int[]{1, -1, -1, 1, 1, -1, 0, 0, 0}, 3, 1);
        assertNotNull(result);
        assertTrue(result.mines().get(1));
        assertTrue(result.safe().get(2));
        assertTrue(result.safe().get(5));
        assertFalse(result.safe().get(1));
    }

    @Test void uncertainSquaresAreNeverClicked() {
        int[] board = {1,-1,-1,-1,-1,-1,-1,-1,-1};
        for (int bombs : new int[]{2, 4}) {
            var result = MineSolver.analyze(board, 3, bombs);
            assertNotNull(result);
            assertTrue(result.safe().isEmpty());
            assertTrue(result.mines().isEmpty());
        }
        var allOutsideSafe = MineSolver.analyze(board, 3, 1);
        assertEquals(5, allOutsideSafe.safe().cardinality());
    }

    @Test void inconsistentAndCompletedBoardsDoNotTriggerAnotherClick() {
        assertNull(MineSolver.analyze(new int[]{3, -1, -1, 1}, 2, 1));
        assertNull(MineSolver.analyze(new int[]{1, 1, 1, -1}, 2, 1));
    }

    @Test void budgetExhaustionDoesNotTriggerGuessing() {
        int[] board = new int[19 * 19];
        Arrays.fill(board, -1);
        for (int x = 1; x < 19; x += 3)
            for (int z = 1; z < 19; z += 3) board[z * 19 + x] = 1;
        assertTrue(MineSolver.analyze(board, 19, 50).safe().isEmpty());
    }

    @Test void singleClickWaitsForServerAndFloodRevealsToSettle() {
        var sync = new BoardSync();
        sync.sent(21, 5);
        assertEquals(BoardSync.State.WAIT, sync.check(21, 40, 2));
        assertEquals(BoardSync.State.WAIT, sync.check(22, 41, 2));
        assertEquals(BoardSync.State.WAIT, sync.check(23, 42, 2));
        assertEquals(BoardSync.State.WAIT, sync.check(23, 43, 2));
        assertEquals(BoardSync.State.READY, sync.check(23, 44, 2));
        sync.sent(23, 44);
        assertEquals(BoardSync.State.TIMEOUT, sync.check(23, 125, 2));
        sync.reset();
        assertEquals(BoardSync.State.READY, sync.check(23, 126, 0));
    }
}
