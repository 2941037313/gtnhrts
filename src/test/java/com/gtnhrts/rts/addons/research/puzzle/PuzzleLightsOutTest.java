package com.gtnhrts.rts.addons.research.puzzle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

final class PuzzleLightsOutTest {
    @Test
    void oneCellUniqueSolutionPressesExactlyThatCell() {
        PuzzleSolution on = PuzzleSolver.solve(PuzzleBoard.lightsOut(1, 1, new int[]{1}));
        assertEquals(PuzzleStatus.SOLVED, on.status());
        assertEquals(List.of(PuzzleMove.toggle(0, 0)), on.moves());
        assertEquals(1, on.hints().size());
        assertEquals(PuzzleHintKind.TOGGLE, on.hints().get(0).kind());
        assertEquals(PuzzleProofKind.GF2_GAUSSIAN_ELIMINATION, on.hints().get(0).proof().kind());
        assertTrue(on.hints().get(0).proof().exhaustive() && on.hints().get(0).proof().unique());
        assertTrue(on.proof().facts().contains("rank=1"));
        assertTrue(on.proof().facts().contains("nullity=0"));
        assertTrue(on.proof().facts().contains("self-plus-orthogonal-toggle=true"));
        assertArrayEqualsZero(apply(new int[]{1}, 1, 1, on.moves()));

        PuzzleSolution off = PuzzleSolver.solve(PuzzleBoard.lightsOut(1, 1, new int[]{0}));
        assertEquals(PuzzleStatus.SOLVED, off.status());
        assertTrue(off.hints().isEmpty());
        assertTrue(off.moves().isEmpty());
        assertTrue(off.proof().unique());
        assertFalse(off.autoEligible());
    }

    @Test
    void oneByThreeUniqueGaussianSolutionTogglesAllThreeLights() {
        int[] initial = {1, 1, 1};
        PuzzleSolution result = PuzzleSolver.solve(PuzzleBoard.lightsOut(1, 3, initial));
        assertEquals(PuzzleStatus.SOLVED, result.status());
        assertEquals(List.of(PuzzleMove.toggle(0, 1)), result.moves(),
                "middle press flips left, self and right exactly once");
        assertTrue(result.proof().facts().contains("rank=3"));
        assertTrue(result.proof().facts().contains("nullity=0"));
        assertTrue(result.proof().facts().contains("press-count=1"));
        assertArrayEqualsZero(apply(initial, 1, 3, result.moves()));

        PuzzleSolution another = PuzzleSolver.solve(PuzzleBoard.lightsOut(1, 3, new int[]{1, 0, 0}));
        assertEquals(PuzzleStatus.SOLVED, another.status());
        assertEquals(List.of(PuzzleMove.toggle(0, 1), PuzzleMove.toggle(0, 2)), another.moves());
        assertArrayEqualsZero(apply(new int[]{1, 0, 0}, 1, 3, another.moves()));
    }

    @Test
    void inconsistentParityBoardHasNoSolution() {
        // Both lights share the same two press variables; (1,0) cannot be reached.
        PuzzleSolution result = PuzzleSolver.solve(PuzzleBoard.lightsOut(1, 2, new int[]{1, 0}));
        assertEquals(PuzzleStatus.NO_SOLUTION, result.status());
        assertTrue(result.hints().isEmpty());
        assertTrue(result.moves().isEmpty());
        assertEquals(PuzzleProofKind.GF2_GAUSSIAN_ELIMINATION, result.proof().kind());
        assertTrue(result.proof().facts().contains("inconsistent-row=true"));
        assertTrue(result.proof().facts().contains("rank=1"));
    }

    @Test
    void multipleSolutionsReturnOneMinimumValidSolutionMarkedOptionalAndNotAutoEligible() {
        int[] initial = {1, 1};
        PuzzleSolution result = PuzzleSolver.solve(PuzzleBoard.lightsOut(1, 2, initial));
        assertEquals(PuzzleStatus.AMBIGUOUS, result.status());
        assertEquals(1, result.moves().size());
        assertEquals(List.of(PuzzleMove.toggle(0, 1)), result.moves(), "minimum weight 1, deterministic tie-break");
        assertEquals(1, result.hints().size());
        PuzzleProof proof = result.proof();
        assertEquals(PuzzleProofKind.MINIMUM_WEIGHT_ENUMERATION, proof.kind());
        assertTrue(proof.exhaustive());
        assertFalse(proof.unique());
        assertTrue(proof.facts().contains("nullity=1"));
        assertTrue(proof.facts().contains("solution-count=2"));
        assertTrue(proof.facts().contains("minimum-weight=1"));
        assertTrue(proof.facts().contains("enumerated-all-solutions=true"));
        PuzzleProof hintProof = result.hints().get(0).proof();
        assertFalse(hintProof.unique());
        assertTrue(hintProof.facts().contains("not-unique-optional"));
        assertFalse(result.hasProvedHints(), "optional minimal solution is not an automatic proof-only step");
        assertFalse(result.autoEligible());
        assertTrue(PuzzleSolver.nextHint(PuzzleBoard.lightsOut(1, 2, initial)).isEmpty());
        assertArrayEqualsZero(apply(initial, 1, 2, result.moves()));
    }

    @Test
    void fiveByFiveSolvableBoardReturnsMinimumOfFourAffineSolutionsAndVerifiesByToggle() {
        int rows = 5;
        int cols = 5;
        int[] initial = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
        List<PuzzleMove> seedPresses = List.of(PuzzleMove.toggle(0, 0), PuzzleMove.toggle(1, 2),
                PuzzleMove.toggle(2, 4), PuzzleMove.toggle(4, 1));
        initial = apply(initial, rows, cols, seedPresses);
        PuzzleSolution result = PuzzleSolver.solve(PuzzleBoard.lightsOut(rows, cols, initial));
        assertEquals(PuzzleStatus.AMBIGUOUS, result.status(), "5x5 Lights Out nullspace has 4 affine solutions");
        assertFalse(result.autoEligible());
        assertEquals(PuzzleProofKind.MINIMUM_WEIGHT_ENUMERATION, result.proof().kind());
        assertTrue(result.proof().facts().contains("rank=23"));
        assertTrue(result.proof().facts().contains("nullity=2"));
        assertTrue(result.proof().facts().contains("solution-count=4"));
        assertTrue(result.proof().facts().contains("enumerated-all-solutions=true"));
        assertTrue(result.moves().size() <= seedPresses.size(), "minimum is no heavier than the seeding presses");
        assertTrue(result.proof().facts().contains("minimum-weight=" + result.moves().size()));
        assertArrayEqualsZero(apply(initial, rows, cols, result.moves()));
        for (PuzzleHint hint : result.hints()) {
            assertEquals(PuzzleHintKind.TOGGLE, hint.kind());
            assertFalse(hint.proof().unique());
        }
    }

    @Test
    void unsupportedValuesHiddenFlagsRulesAndBudgetsAreNeverTreatedAsNoSolution() {
        assertEquals(PuzzleStatus.UNSUPPORTED,
                PuzzleSolver.solve(PuzzleBoard.lightsOut(1, 2, new int[]{0, 2})).status());
        PuzzleBoard base = PuzzleBoard.lightsOut(1, 2, new int[]{1, 1});
        PuzzleCell[] hidden = base.cells().toArray(PuzzleCell[]::new);
        hidden[0] = PuzzleCell.hiddenMine(0, 0, false);
        assertEquals(PuzzleStatus.UNSUPPORTED, PuzzleSolver.solve(
                new PuzzleBoard(PuzzleKind.LIGHTS_OUT, 1, 2, 1, List.of(hidden))).status());
        PuzzleCell[] flagged = base.cells().toArray(PuzzleCell[]::new);
        flagged[0] = new PuzzleCell(0, 0, 1, true, true);
        assertEquals(PuzzleStatus.UNSUPPORTED, PuzzleSolver.solve(
                new PuzzleBoard(PuzzleKind.LIGHTS_OUT, 1, 2, 1, List.of(flagged))).status());
        PuzzleBoard badRules = new PuzzleBoard(PuzzleKind.LIGHTS_OUT, 1, 2, 2, base.cells());
        assertEquals(PuzzleStatus.UNSUPPORTED, PuzzleSolver.solve(badRules).status());

        int[] five = new int[25];
        for (int i = 0; i < 25; i++) five[i] = 1;
        PuzzleSolution branchLimited = PuzzleSolver.solve(PuzzleBoard.lightsOut(5, 5, five),
                PuzzleBudget.of(25, 200_000, 1));
        assertEquals(PuzzleStatus.UNRESOLVED, branchLimited.status());
        assertTrue(branchLimited.hints().isEmpty());
        assertTrue(branchLimited.moves().isEmpty());
        PuzzleSolution nodeLimited = PuzzleSolver.solve(PuzzleBoard.lightsOut(5, 5, five),
                PuzzleBudget.of(25, 2, 64));
        assertEquals(PuzzleStatus.UNRESOLVED, nodeLimited.status());
        assertTrue(nodeLimited.moves().isEmpty());
        AtomicBoolean cancel = new AtomicBoolean(true);
        assertEquals(PuzzleStatus.UNRESOLVED, PuzzleSolver.solve(base,
                PuzzleBudget.defaults().withCancellation(cancel::get)).status());
        assertEquals(PuzzleStatus.UNRESOLVED, PuzzleSolver.solve(base,
                PuzzleBudget.defaults().withDeadlineNanos(1L)).status());
    }

    private static int[] apply(int[] initial, int rows, int cols, List<PuzzleMove> moves) {
        int[] state = initial.clone();
        for (PuzzleMove move : moves) {
            int r = move.row();
            int c = move.col();
            int[][] around = {{0, 0}, {-1, 0}, {1, 0}, {0, -1}, {0, 1}};
            for (int[] d : around) {
                int nr = r + d[0];
                int nc = c + d[1];
                if (nr >= 0 && nr < rows && nc >= 0 && nc < cols) state[nr * cols + nc] ^= 1;
            }
        }
        return state;
    }

    private static void assertArrayEqualsZero(int[] values) {
        for (int value : values) assertEquals(0, value);
    }
}
