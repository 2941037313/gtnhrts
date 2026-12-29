package com.rtsforeman.legacy.features.lootgames;

import java.util.*;

/** 只读已揭开的数字。旗子也当未知格推算，避免把玩家的误标当成确定的雷。 */
final class MineSolver {
    static final int HIDDEN = -1;
    record Analysis(BitSet safe, BitSet mines) {}
    private record Rule(BitSet cells, int mines) {}
    private final int n, bombs;
    private final int[] board;
    private final BitSet hidden = new BitSet(), known = new BitSet();
    private final List<Rule> rules = new ArrayList<>();
    private final BitSet possibleMines = new BitSet(), possibleSafe = new BitSet();
    private int[] frontier;
    private int budget = 30000, free;
    private boolean found, freeMine, freeSafe;

    private MineSolver(int[] board, int n, int bombs) {
        this.board = board;
        this.n = n;
        this.bombs = bombs;
    }

    static Analysis analyze(int[] board, int n, int bombs) {
        if (n < 2 || n > 32 || board.length != n * n || bombs < 0) return null;
        return new MineSolver(board, n, bombs).solve();
    }

    private Analysis solve() {
        for (int i = 0; i < board.length; i++) {
            if (board[i] == HIDDEN) hidden.set(i);
            else if (board[i] < 0 || board[i] > 8) return null;
        }
        if (hidden.cardinality() <= bombs) return null;
        for (int i = 0; i < board.length; i++) {
            if (board[i] == HIDDEN) continue;
            BitSet around = new BitSet();
            for (int z = Math.max(0, i / n - 1); z <= Math.min(n - 1, i / n + 1); z++)
                for (int x = Math.max(0, i % n - 1); x <= Math.min(n - 1, i % n + 1); x++)
                    if (hidden.get(z * n + x)) around.set(z * n + x);
            if (around.cardinality() < board[i]) return null;
            if (!around.isEmpty()) rules.add(new Rule(around, board[i]));
        }

        // 先消去必雷格。常见局面在这里就能找到安全步，不需要枚举。
        while (true) {
            int before = known.cardinality();
            BitSet safe = new BitSet();
            for (Rule r : rules) {
                BitSet unknown = (BitSet) r.cells.clone();
                unknown.andNot(known);
                int left = r.mines - (r.cells.cardinality() - unknown.cardinality());
                if (left < 0 || left > unknown.cardinality()) return null;
                if (left == 0) safe.or(unknown);
                else if (left == unknown.cardinality()) known.or(unknown);
            }
            if (known.cardinality() > bombs || known.intersects(safe)) return null;
            if (known.cardinality() != before) continue;
            hidden.andNot(known);
            if (known.cardinality() == bombs) safe.or(hidden);
            if (!safe.isEmpty()) return new Analysis(safe, known);
            break;
        }
        BitSet edge = new BitSet();
        int[] degree = new int[board.length];
        for (Rule r : rules) {
            edge.or(r.cells);
            for (int i = r.cells.nextSetBit(0); i >= 0; i = r.cells.nextSetBit(i + 1)) degree[i]++;
        }
        edge.andNot(known);
        free = hidden.cardinality() - edge.cardinality();
        frontier = edge.stream().boxed().sorted(Comparator.comparingInt(i -> -degree[i]))
                .mapToInt(Integer::intValue).toArray();
        if (frontier.length <= 80) enumerate(0, bombs - known.cardinality());
        else budget = -1;
        // 超预算的局部枚举不能作为安全依据，只保留前面已证明的雷。
        BitSet safe = new BitSet();
        if (budget < 0) return new Analysis(safe, known);
        if (!found) return null;
        for (int i = hidden.nextSetBit(0); i >= 0; i = hidden.nextSetBit(i + 1)) {
            if (!(edge.get(i) ? possibleMines.get(i) : freeMine)) safe.set(i);
            if (!(edge.get(i) ? possibleSafe.get(i) : freeSafe)) known.set(i);
        }
        return new Analysis(safe, known);
    }

    // 只区分是否存在可行布局，避免把接近零的概率误判成安全。
    private void enumerate(int depth, int remaining) {
        if (--budget < 0 || remaining < 0 || remaining > frontier.length - depth + free) return;
        if (depth == frontier.length) {
            found = true;
            freeMine |= remaining > 0;
            freeSafe |= remaining < free;
            for (int cell : frontier) (known.get(cell) ? possibleMines : possibleSafe).set(cell);
            return;
        }
        int cell = frontier[depth];
        hidden.clear(cell);
        for (int value = 0; value <= 1 && budget >= 0; value++) {
            known.set(cell, value == 1);
            boolean ok = true;
            for (Rule r : rules) {
                if (!r.cells.get(cell)) continue;
                int need = r.mines, left = 0;
                for (int i = r.cells.nextSetBit(0); i >= 0; i = r.cells.nextSetBit(i + 1)) {
                    if (known.get(i)) need--;
                    if (hidden.get(i)) left++;
                }
                if (need < 0 || need > left) { ok = false; break; }
            }
            if (ok) enumerate(depth + 1, remaining - value);
        }
        known.clear(cell);
        hidden.set(cell);
    }
}
