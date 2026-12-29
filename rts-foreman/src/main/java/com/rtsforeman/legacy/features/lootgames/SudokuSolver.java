package com.rtsforeman.legacy.features.lootgames;

/** 只使用题面数字，用户填入的数值不作为约束。下标为 z * 9 + x。 */
final class SudokuSolver {
    private final int[] cells;
    private final int[] masks = new int[27];
    private int budget = 200_000;

    private SudokuSolver(int[] clues) { cells = clues.clone(); }

    static int[] solve(int[] clues) {
        if (clues.length != 81) return null;
        SudokuSolver s = new SudokuSolver(clues);
        int given = 0;
        for (int i = 0; i < 81; i++) {
            int v = clues[i];
            if (v == 0) continue;
            if (v < 1 || v > 9 || (s.free(i) & 1 << v) == 0) return null;
            s.toggle(i, 1 << v);
            given++;
        }
        return given > 0 && s.fill() ? s.cells : null;
    }

    private static int box(int i) { return 18 + i / 27 * 3 + i % 9 / 3; }
    private int free(int i) { return 0x3fe & ~(masks[i / 9] | masks[9 + i % 9] | masks[box(i)]); }

    private void toggle(int i, int bit) {
        masks[i / 9] ^= bit;
        masks[9 + i % 9] ^= bit;
        masks[box(i)] ^= bit;
    }

    private boolean fill() {
        if (--budget < 0) return false;
        int next = -1, options = 0, min = 10;
        for (int i = 0; i < 81; i++) {
            if (cells[i] != 0) continue;
            int bits = free(i), n = Integer.bitCount(bits);
            if (n == 0) return false;
            if (n < min) { next = i; options = bits; min = n; }
        }
        if (next < 0) return true;
        while (options != 0) {
            int bit = Integer.lowestOneBit(options);
            cells[next] = Integer.numberOfTrailingZeros(bit);
            toggle(next, bit);
            if (fill()) return true;
            toggle(next, bit);
            cells[next] = 0;
            options ^= bit;
        }
        return false;
    }
}
