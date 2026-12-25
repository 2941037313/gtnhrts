package com.gtnhrts.rts.test.addons.research.puzzle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import org.junit.jupiter.api.Test;

/**
 * Pure-classpath independent oracle fixtures. rtsPureTest deliberately has no rtsAddons output
 * (build pureOutputs only six pure modules), so this class cannot import production solvers without
 * a build change. Actual addons.research.puzzle production tests are in r2Test.
 */
final class PuzzlePureContractTest {
    private static final String SOLVED =
            "534678912" + "672195348" + "198342567" + "859761423" + "426853791"
            + "713924856" + "961537284" + "287419635" + "345286179";
    private static final String UNIQUE_PUZZLE =
            "530070000" + "600195000" + "098000060" + "800060003" + "400803001"
            + "700020006" + "060000280" + "000419005" + "000080079";

    @Test
    void pureFixtureSudokuSolutionAndPuzzleHaveWellFormedUnits() {
        assertEquals(0x3FE, unitMask(SOLVED, 0));
        for (int i = 0; i < 9; i++) {
            int row = 0;
            int col = 0;
            int box = 0;
            for (int j = 0; j < 9; j++) {
                row |= 1 << (SOLVED.charAt(i * 9 + j) - '0');
                col |= 1 << (SOLVED.charAt(j * 9 + i) - '0');
                int r = (i / 3) * 3 + j / 3;
                int c = (i % 3) * 3 + j % 3;
                box |= 1 << (SOLVED.charAt(r * 9 + c) - '0');
            }
            assertEquals(0x3FE, row);
            assertEquals(0x3FE, col);
            assertEquals(0x3FE, box);
        }
        int blanks = 0;
        for (int i = 0; i < 81; i++) {
            char g = UNIQUE_PUZZLE.charAt(i);
            char s = SOLVED.charAt(i);
            if (g == '0') blanks++;
            else {
                assertEquals(s, g, "puzzle givens must be part of the fixture solution");
            }
        }
        assertEquals(51, blanks);
    }

    @Test
    void pureGf2ReferenceConfirmsFiveByFiveLightsOutRank23Nullity2() {
        int rows = 5;
        int cols = 5;
        int n = rows * cols;
        long[] matrix = new long[n];
        int[][] around = {{0, 0}, {-1, 0}, {1, 0}, {0, -1}, {0, 1}};
        for (int eq = 0; eq < n; eq++) {
            int r = eq / cols;
            int c = eq % cols;
            long row = 0L;
            for (int[] d : around) {
                int pr = r + d[0];
                int pc = c + d[1];
                if (pr >= 0 && pr < rows && pc >= 0 && pc < cols) row ^= 1L << (pr * cols + pc);
            }
            // Arbitrary parity RHS bit for rank/nullity; rank is independent of RHS.
            if ((eq & 1) == 0) row |= 1L << n;
            matrix[eq] = row;
        }
        int rank = 0;
        for (int col = 0; col < n; col++) {
            int pivot = -1;
            for (int r = rank; r < n; r++) {
                if ((matrix[r] & (1L << col)) != 0L) {
                    pivot = r;
                    break;
                }
            }
            if (pivot < 0) continue;
            long temp = matrix[rank];
            matrix[rank] = matrix[pivot];
            matrix[pivot] = temp;
            for (int r = 0; r < n; r++) {
                if (r != rank && (matrix[r] & (1L << col)) != 0L) matrix[r] ^= matrix[rank];
            }
            rank++;
        }
        assertEquals(23, rank);
        assertEquals(2, n - rank);
    }

    @Test
    void pureMinesweeperModelCountsForOneByThreeFixturesAreOneAndTwo() {
        assertEquals(1, models(new int[]{-1, 0, -1}));
        assertEquals(1, models(new int[]{-1, 2, -1}));
        assertEquals(2, models(new int[]{-1, 1, -1}));
    }

    private static int unitMask(String grid, int row) {
        int mask = 0;
        for (int c = 0; c < 9; c++) mask |= 1 << (grid.charAt(row * 9 + c) - '0');
        return mask;
    }

    private static int models(int[] row) {
        int count = 0;
        for (int a = 0; a <= 1; a++) {
            for (int b = 0; b <= 1; b++) {
                if (a + b == row[1]) count++;
            }
        }
        return count;
    }
}
