package com.gtnhrts.rts.addons.research.puzzle;

import com.gtnhrts.rts.addons.research.puzzle.PuzzleHint.CellRef;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Deterministic, side-effect-free solver. It accepts only an explicit visible board; it never
 * samples, guesses or invokes an interaction. Exhausted budgets/cancellation return UNRESOLVED,
 * never "no solution"; ambiguous boards never receive guessed hints.
 */
public final class PuzzleSolver {
    private PuzzleSolver() {
    }

    public static PuzzleSolution solve(PuzzleBoard board) {
        return solve(board, PuzzleBudget.defaults());
    }

    public static PuzzleSolution solve(PuzzleBoard board, PuzzleBudget budget) {
        Objects.requireNonNull(board, "board");
        Objects.requireNonNull(budget, "budget");
        if (budget.expired()) return simple(board.kind(), PuzzleStatus.UNRESOLVED, "cancelled-or-deadline");
        long cells = (long) board.rows() * board.cols();
        if (cells > budget.maxCells()) return simple(board.kind(), PuzzleStatus.UNRESOLVED, "cell-budget-exhausted");
        if (board.rulesetVersion() != PuzzleBoard.STANDARD_RULESET) {
            return simple(board.kind(), PuzzleStatus.UNSUPPORTED, "unknown-ruleset-version");
        }
        return switch (board.kind()) {
            case MINESWEEPER -> solveMinesweeper(board, budget);
            case SUDOKU -> solveSudoku(board, budget);
            case LIGHTS_OUT -> solveLightsOut(board, budget);
        };
    }

    public static Optional<PuzzleHint> nextHint(PuzzleBoard board) {
        return nextHint(board, PuzzleBudget.defaults());
    }

    public static Optional<PuzzleHint> nextHint(PuzzleBoard board, PuzzleBudget budget) {
        PuzzleSolution solution = solve(board, budget);
        if (!solution.autoEligible()) return Optional.empty();
        return Optional.of(solution.hints().get(0));
    }

    private static PuzzleSolution simple(PuzzleKind kind, PuzzleStatus status, String reason) {
        return PuzzleSolution.simple(kind, status, reason);
    }

    // ------------------------------------------------------------------ Minesweeper

    private record MineConstraint(int clueRow, int clueCol, int need, int[] variables) {
    }

    private static final class Counter {
        long nodes;
        boolean exceeded;

        boolean tick(PuzzleBudget budget) {
            if (exceeded) return false;
            if (budget.expired() || nodes >= budget.maxSearchNodes()) {
                exceeded = true;
                return false;
            }
            nodes++;
            return true;
        }
    }

    private static final class UnionFind {
        final int[] parent;

        UnionFind(int n) {
            parent = new int[n];
            for (int i = 0; i < n; i++) parent[i] = i;
        }

        int find(int x) {
            int p = parent[x];
            while (p != parent[p]) p = parent[p];
            while (x != p) {
                int next = parent[x];
                parent[x] = p;
                x = next;
            }
            return p;
        }

        void union(int a, int b) {
            int ra = find(a);
            int rb = find(b);
            if (ra != rb) parent[Math.max(ra, rb)] = Math.min(ra, rb);
        }
    }

    private static PuzzleSolution solveMinesweeper(PuzzleBoard board, PuzzleBudget budget) {
        int rows = board.rows();
        int cols = board.cols();
        int n = rows * cols;
        boolean[] hidden = new boolean[n];
        boolean[] flagged = new boolean[n];
        int[] value = new int[n];
        int[] variableOf = new int[n];
        Arrays.fill(variableOf, -1);
        int variableCount = 0;
        for (int i = 0; i < n; i++) {
            PuzzleCell c = board.cell(i);
            if (c.visible()) {
                if (c.value() < 0 || c.value() > 8) {
                    return simple(PuzzleKind.MINESWEEPER, PuzzleStatus.UNSUPPORTED, "invalid-visible-clue");
                }
                value[i] = c.value();
            } else {
                hidden[i] = true;
                flagged[i] = c.flagged();
                variableOf[i] = variableCount++;
            }
        }
        if (variableCount == 0) {
            return new PuzzleSolution(PuzzleKind.MINESWEEPER, PuzzleStatus.SOLVED, List.of(), List.of(),
                    PuzzleProof.of(PuzzleProofKind.RULE_VALIDATION, true, true, "all-cells-visible"),
                    "all-cells-visible");
        }
        int[][] directions = {{-1, -1}, {-1, 0}, {-1, 1}, {0, -1}, {0, 1}, {1, -1}, {1, 0}, {1, 1}};
        List<MineConstraint> constraints = new ArrayList<>();
        UnionFind union = new UnionFind(variableCount);
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                int clueIndex = r * cols + c;
                if (hidden[clueIndex]) continue;
                int[] vars = new int[8];
                int count = 0;
                for (int[] d : directions) {
                    int nr = r + d[0];
                    int nc = c + d[1];
                    if (nr < 0 || nr >= rows || nc < 0 || nc >= cols) continue;
                    int neighbor = nr * cols + nc;
                    if (hidden[neighbor]) vars[count++] = variableOf[neighbor];
                }
                int need = value[clueIndex];
                if (need < 0 || need > count) {
                    return new PuzzleSolution(PuzzleKind.MINESWEEPER, PuzzleStatus.NO_SOLUTION, List.of(), List.of(),
                            PuzzleProof.of(PuzzleProofKind.NEIGHBOR_CONSTRAINT, true, false,
                                    "clue=" + need, "unknown-neighbors=" + count, "no-valid-assignment"),
                            "clue-exceeds-unknown-neighbors");
                }
                if (count == 0) {
                    if (need != 0) {
                        return new PuzzleSolution(PuzzleKind.MINESWEEPER, PuzzleStatus.NO_SOLUTION, List.of(),
                                List.of(), PuzzleProof.of(PuzzleProofKind.NEIGHBOR_CONSTRAINT, true, false,
                                "clue=" + need, "unknown-neighbors=0", "no-valid-assignment"),
                                "clue-contradicts-visible-neighbors");
                    }
                    continue;
                }
                vars = Arrays.copyOf(vars, count);
                Arrays.sort(vars);
                for (int i = 1; i < vars.length; i++) union.union(vars[0], vars[i]);
                constraints.add(new MineConstraint(r, c, need, vars));
            }
        }
        if (constraints.isEmpty()) {
            return simple(PuzzleKind.MINESWEEPER, PuzzleStatus.AMBIGUOUS, "no-visible-constraints-on-hidden-cells");
        }
        // Component grouping is deterministic: variables are row-major; constraints grouped by their
        // smallest variable root and kept in clue row-major order.
        Map<Integer, List<Integer>> componentVars = new LinkedHashMap<>();
        for (int v = 0; v < variableCount; v++) {
            boolean constrained = false;
            for (MineConstraint con : constraints) {
                if (Arrays.binarySearch(con.variables(), v) >= 0) {
                    constrained = true;
                    break;
                }
            }
            if (constrained) componentVars.computeIfAbsent(union.find(v), k -> new ArrayList<>()).add(v);
        }
        Map<Integer, List<MineConstraint>> componentConstraints = new LinkedHashMap<>();
        for (MineConstraint con : constraints) {
            int root = union.find(con.variables()[0]);
            componentConstraints.computeIfAbsent(root, k -> new ArrayList<>()).add(con);
        }
        boolean[] provenSafe = new boolean[variableCount];
        boolean[] provenMine = new boolean[variableCount];
        boolean[] constrainedVar = new boolean[variableCount];
        int[] componentModels = new int[variableCount];
        Counter counter = new Counter();
        int totalModels = 0;
        int totalComponents = 0;
        for (Map.Entry<Integer, List<Integer>> entry : componentVars.entrySet()) {
            int root = entry.getKey();
            List<Integer> vars = entry.getValue();
            if (counter.exceeded || budget.expired()) {
                return simple(PuzzleKind.MINESWEEPER, PuzzleStatus.UNRESOLVED, "search-budget-exhausted");
            }
            totalComponents++;
            List<MineConstraint> compCons = componentConstraints.getOrDefault(root, List.of());
            int[] globalToLocal = new int[variableCount];
            Arrays.fill(globalToLocal, -1);
            for (int i = 0; i < vars.size(); i++) globalToLocal[vars.get(i)] = i;
            int localCount = vars.size();
            int[] needRemaining = new int[compCons.size()];
            int[] unassigned = new int[compCons.size()];
            int[][] consLocal = new int[compCons.size()][];
            List<List<Integer>> varConstraints = new ArrayList<>();
            for (int i = 0; i < localCount; i++) varConstraints.add(new ArrayList<>());
            for (int ci = 0; ci < compCons.size(); ci++) {
                MineConstraint con = compCons.get(ci);
                needRemaining[ci] = con.need();
                int[] local = new int[con.variables().length];
                for (int vi = 0; vi < local.length; vi++) {
                    local[vi] = globalToLocal[con.variables()[vi]];
                    varConstraints.get(local[vi]).add(ci);
                }
                Arrays.sort(local);
                consLocal[ci] = local;
                unassigned[ci] = local.length;
            }
            boolean[] assignment = new boolean[localCount];
            boolean[] couldMine = new boolean[localCount];
            boolean[] couldSafe = new boolean[localCount];
            int[] models = {0};
            boolean[] branchExceeded = {false};
            enumerateMineModels(0, assignment, varConstraints, needRemaining, unassigned, couldMine, couldSafe,
                    models, budget, counter, branchExceeded, -1, -1);
            if (counter.exceeded || budget.expired()) {
                return simple(PuzzleKind.MINESWEEPER, PuzzleStatus.UNRESOLVED, "search-budget-exhausted");
            }
            if (branchExceeded[0]) {
                return simple(PuzzleKind.MINESWEEPER, PuzzleStatus.UNRESOLVED, "branch-budget-exhausted");
            }
            if (models[0] == 0) {
                return new PuzzleSolution(PuzzleKind.MINESWEEPER, PuzzleStatus.NO_SOLUTION, List.of(), List.of(),
                        PuzzleProof.of(PuzzleProofKind.NEIGHBOR_CONSTRAINT, true, false,
                                "component=" + root, "models=0", "constraints-unsatisfiable"),
                        "minesweeper-constraints-contradiction");
            }
            totalModels += models[0];
            for (int i = 0; i < localCount; i++) {
                int global = vars.get(i);
                constrainedVar[global] = true;
                componentModels[global] = models[0];
                if (!couldMine[i]) provenSafe[global] = true;
                if (!couldSafe[i]) provenMine[global] = true;
            }
        }
        List<PuzzleHint> hints = new ArrayList<>();
        for (int cell = 0; cell < n; cell++) {
            if (!hidden[cell]) continue;
            int v = variableOf[cell];
            if (!constrainedVar[v]) continue;
            int r = cell / cols;
            int c = cell % cols;
            PuzzleProof proof = PuzzleProof.of(PuzzleProofKind.EXACT_COMBINATION, true, false,
                    "component-models=" + componentModels[v],
                    "cell-safe-in-every-model=" + (provenSafe[v]),
                    "cell-mine-in-every-model=" + (provenMine[v]));
            if (provenSafe[v] && !flagged[cell]) {
                hints.add(PuzzleHint.of(PuzzleHintKind.SAFE_CLICK, PuzzleMove.reveal(r, c), proof));
            } else if (provenMine[v] && !flagged[cell]) {
                hints.add(PuzzleHint.of(PuzzleHintKind.MINE_FLAG, PuzzleMove.flag(r, c), proof));
            }
        }
        if (!hints.isEmpty()) {
            List<PuzzleMove> moves = hints.stream().map(PuzzleHint::move).toList();
            return new PuzzleSolution(PuzzleKind.MINESWEEPER, PuzzleStatus.PROGRESS, hints, moves,
                    PuzzleProof.of(PuzzleProofKind.EXACT_COMBINATION, true, false,
                            "constraint-components=" + totalComponents, "complete-models=" + totalModels,
                            "hints-proven-in-all-models=" + hints.size()),
                    "proved-steps-from-all-constraint-models");
        }
        return simple(PuzzleKind.MINESWEEPER, PuzzleStatus.AMBIGUOUS,
                "no-cell-has-same-state-in-all-models-or-remaining-hidden-unconstrained");
    }

    private static void enumerateMineModels(int index, boolean[] assignment, List<List<Integer>> varConstraints,
            int[] needRemaining, int[] unassigned, boolean[] couldMine, boolean[] couldSafe, int[] models,
            PuzzleBudget budget, Counter counter, boolean[] branchExceeded, int changedConstraint, int dummy) {
        if (counter.exceeded || branchExceeded[0]) return;
        if (!counter.tick(budget)) return;
        if (index == assignment.length) {
            for (int need : needRemaining) if (need != 0) return;
            models[0]++;
            if (models[0] > budget.maxBranches()) {
                branchExceeded[0] = true;
                return;
            }
            for (int i = 0; i < assignment.length; i++) {
                if (assignment[i]) couldMine[i] = true;
                else couldSafe[i] = true;
            }
            return;
        }
        List<Integer> touching = varConstraints.get(index);
        // bit 0: safe
        for (int ci : touching) unassigned[ci]--;
        boolean feasible = true;
        for (int ci : touching) {
            if (needRemaining[ci] < 0 || needRemaining[ci] > unassigned[ci]) feasible = false;
        }
        if (feasible) {
            assignment[index] = false;
            enumerateMineModels(index + 1, assignment, varConstraints, needRemaining, unassigned, couldMine, couldSafe,
                    models, budget, counter, branchExceeded, -1, -1);
        }
        // bit 1: mine
        feasible = true;
        for (int ci : touching) {
            needRemaining[ci]--;
            if (needRemaining[ci] < 0 || needRemaining[ci] > unassigned[ci]) feasible = false;
        }
        if (feasible) {
            assignment[index] = true;
            enumerateMineModels(index + 1, assignment, varConstraints, needRemaining, unassigned, couldMine, couldSafe,
                    models, budget, counter, branchExceeded, -1, -1);
        }
        for (int ci : touching) {
            needRemaining[ci]++;
            unassigned[ci]++;
        }
    }

    // ------------------------------------------------------------------ Sudoku

    private record LogicStep(int index, int digit, PuzzleProofKind kind, String fact) {
    }

    private static final class SudokuState {
        final int[] g = new int[81];
        final int[] row = new int[9];
        final int[] col = new int[9];
        final int[] box = new int[9];
        boolean contradiction;

        SudokuState copy() {
            SudokuState s = new SudokuState();
            System.arraycopy(g, 0, s.g, 0, 81);
            System.arraycopy(row, 0, s.row, 0, 9);
            System.arraycopy(col, 0, s.col, 0, 9);
            System.arraycopy(box, 0, s.box, 0, 9);
            s.contradiction = contradiction;
            return s;
        }

        static int boxOf(int index) {
            int r = index / 9;
            int c = index % 9;
            return (r / 3) * 3 + c / 3;
        }

        boolean assign(int index, int digit) {
            if (digit < 1 || digit > 9 || g[index] != 0) {
                contradiction = true;
                return false;
            }
            int bit = 1 << digit;
            int r = index / 9;
            int c = index % 9;
            int b = boxOf(index);
            if ((row[r] & bit) != 0 || (col[c] & bit) != 0 || (box[b] & bit) != 0) {
                contradiction = true;
                return false;
            }
            g[index] = digit;
            row[r] |= bit;
            col[c] |= bit;
            box[b] |= bit;
            return true;
        }

        int candidates(int index) {
            int r = index / 9;
            int c = index % 9;
            int b = boxOf(index);
            return (~(row[r] | col[c] | box[b])) & 0x3FE;
        }

        boolean full() {
            for (int v : g) if (v == 0) return false;
            return true;
        }
    }

    private static PuzzleSolution solveSudoku(PuzzleBoard board, PuzzleBudget budget) {
        if (board.rows() != 9 || board.cols() != 9) {
            return simple(PuzzleKind.SUDOKU, PuzzleStatus.UNSUPPORTED, "sudoku-requires-9x9");
        }
        int[] givens = new int[81];
        for (int i = 0; i < 81; i++) {
            PuzzleCell c = board.cell(i);
            if (!c.visible() || c.flagged()) {
                return simple(PuzzleKind.SUDOKU, PuzzleStatus.UNSUPPORTED, "sudoku-requires-fully-visible-board");
            }
            if (c.value() < 0 || c.value() > 9) {
                return simple(PuzzleKind.SUDOKU, PuzzleStatus.UNSUPPORTED, "sudoku-value-out-of-range");
            }
            givens[i] = c.value();
        }
        SudokuState state = new SudokuState();
        for (int i = 0; i < 81; i++) {
            if (givens[i] == 0) continue;
            if (!state.assign(i, givens[i])) {
                return new PuzzleSolution(PuzzleKind.SUDOKU, PuzzleStatus.NO_SOLUTION, List.of(), List.of(),
                        PuzzleProof.of(PuzzleProofKind.RULE_VALIDATION, true, false,
                                "given-conflict=true", "conflicting-cell=" + (i / 9) + "," + (i % 9)),
                        "given-digit-conflicts-with-unit");
            }
        }
        List<LogicStep> logicalSteps = new ArrayList<>();
        boolean exhaustedByLogic = false;
        while (!state.contradiction) {
            if (budget.expired()) return simple(PuzzleKind.SUDOKU, PuzzleStatus.UNRESOLVED, "cancelled-or-deadline");
            boolean changed = false;
            // Naked singles, row-major.
            for (int i = 0; i < 81; i++) {
                if (state.g[i] != 0) continue;
                int mask = state.candidates(i);
                if (mask == 0) {
                    state.contradiction = true;
                    break;
                }
                if ((mask & (mask - 1)) == 0) {
                    int digit = Integer.numberOfTrailingZeros(mask);
                    String fact = "candidate-mask=" + Integer.toHexString(mask);
                    if (!state.assign(i, digit)) break;
                    logicalSteps.add(new LogicStep(i, digit, PuzzleProofKind.NAKED_SINGLE, fact));
                    changed = true;
                }
            }
            if (state.contradiction || changed) continue;
            // Hidden singles in rows, columns, boxes for digits 1..9.
            boolean assigned = false;
            for (int unit = 0; unit < 27 && !assigned; unit++) {
                for (int digit = 1; digit <= 9 && !assigned; digit++) {
                    int bit = 1 << digit;
                    int count = 0;
                    int last = -1;
                    for (int pos = 0; pos < 9; pos++) {
                        int index = unitIndex(unit, pos);
                        if (state.g[index] != 0) continue;
                        if ((state.candidates(index) & bit) != 0) {
                            count++;
                            last = index;
                        }
                    }
                    if (count == 1) {
                        String fact = "unit=" + (unit < 9 ? "row" + unit : unit < 18 ? "col" + (unit - 9)
                                : "box" + (unit - 18)) + ";digit=" + digit + ";only-position=" + last;
                        if (!state.assign(last, digit)) break;
                        logicalSteps.add(new LogicStep(last, digit, PuzzleProofKind.HIDDEN_SINGLE, fact));
                        assigned = true;
                        changed = true;
                    }
                }
            }
            if (!changed) break;
        }
        if (state.contradiction) {
            return new PuzzleSolution(PuzzleKind.SUDOKU, PuzzleStatus.NO_SOLUTION, List.of(), List.of(),
                    PuzzleProof.of(PuzzleProofKind.RULE_VALIDATION, true, false,
                            "propagation-contradiction=true", "assigned=" + countFilled(state.g)),
                    "sudoku-propagation-contradiction");
        }
        if (state.full()) {
            List<PuzzleHint> hints = new ArrayList<>();
            for (LogicStep step : logicalSteps) {
                PuzzleProof proof = PuzzleProof.of(step.kind(), true, true, step.fact(), "unit-valid=true");
                hints.add(PuzzleHint.of(PuzzleHintKind.DIGIT_PLACE,
                        PuzzleMove.placeDigit(step.index() / 9, step.index() % 9, step.digit()), proof));
            }
            List<PuzzleMove> moves = hints.stream().map(PuzzleHint::move).toList();
            return new PuzzleSolution(PuzzleKind.SUDOKU, PuzzleStatus.SOLVED, hints, moves,
                    PuzzleProof.of(PuzzleProofKind.NAKED_SINGLE, true, true,
                            "solved-by-logic=true", "logical-steps=" + logicalSteps.size()),
                    "solved-by-single-candidates-without-guessing");
        }
        // Finite exhaustive backtracking (MRV) after deterministic single propagation.
        List<int[]> solutions = new ArrayList<>();
        Counter counter = new Counter();
        searchSudoku(state, solutions, budget, counter);
        if (counter.exceeded || budget.expired()) {
            return simple(PuzzleKind.SUDOKU, PuzzleStatus.UNRESOLVED, "search-budget-exhausted");
        }
        if (solutions.isEmpty()) {
            return new PuzzleSolution(PuzzleKind.SUDOKU, PuzzleStatus.NO_SOLUTION, List.of(), List.of(),
                    PuzzleProof.of(PuzzleProofKind.BRANCH_COVERAGE, true, false,
                            "search-nodes=" + counter.nodes, "complete-assignments=0", "all-branches-refuted"),
                    "sudoku-no-completion");
        }
        if (solutions.size() >= 2) {
            return new PuzzleSolution(PuzzleKind.SUDOKU, PuzzleStatus.AMBIGUOUS, List.of(), List.of(),
                    PuzzleProof.of(PuzzleProofKind.BRANCH_COVERAGE, false, false,
                            "complete-assignments-found=2", "proof-limit=2", "not-unique"),
                    "sudoku-multiple-completions");
        }
        int[] solution = solutions.get(0);
        Map<Integer, LogicStep> logicByCell = new LinkedHashMap<>();
        for (LogicStep step : logicalSteps) logicByCell.put(step.index(), step);
        List<PuzzleHint> hints = new ArrayList<>();
        for (int i = 0; i < 81; i++) {
            if (givens[i] != 0) continue;
            int digit = solution[i];
            LogicStep logic = logicByCell.get(i);
            PuzzleProof proof;
            if (logic != null && logic.digit() == digit) {
                proof = PuzzleProof.of(logic.kind(), true, true, logic.fact(), "unit-valid=true");
            } else {
                proof = PuzzleProof.of(PuzzleProofKind.BRANCH_COVERAGE, true, true,
                        "exhaustive-search-nodes=" + counter.nodes, "unique-completion=true",
                        "all-other-branches-refuted=true");
            }
            hints.add(PuzzleHint.of(PuzzleHintKind.DIGIT_PLACE, PuzzleMove.placeDigit(i / 9, i % 9, digit), proof));
        }
        List<PuzzleMove> moves = hints.stream().map(PuzzleHint::move).toList();
        return new PuzzleSolution(PuzzleKind.SUDOKU, PuzzleStatus.SOLVED, hints, moves,
                PuzzleProof.of(PuzzleProofKind.BRANCH_COVERAGE, true, true,
                        "search-nodes=" + counter.nodes, "unique-completion=true", "complete-space-covered=true"),
                "unique-sudoku-completion-proven");
    }

    private static int countFilled(int[] g) {
        int count = 0;
        for (int v : g) if (v != 0) count++;
        return count;
    }

    private static int unitIndex(int unit, int pos) {
        if (unit < 9) return unit * 9 + pos;
        if (unit < 18) return pos * 9 + (unit - 9);
        int baseBox = unit - 18;
        int startRow = (baseBox / 3) * 3;
        int startCol = (baseBox % 3) * 3;
        return (startRow + pos / 3) * 9 + startCol + pos % 3;
    }

    private static void searchSudoku(SudokuState state, List<int[]> solutions, PuzzleBudget budget, Counter counter) {
        if (counter.exceeded || solutions.size() >= 2) return;
        if (!counter.tick(budget)) return;
        int best = -1;
        int bestMask = 0;
        int bestCount = 10;
        for (int i = 0; i < 81; i++) {
            if (state.g[i] != 0) continue;
            int mask = state.candidates(i);
            int count = Integer.bitCount(mask);
            if (count == 0) return;
            if (count < bestCount) {
                bestCount = count;
                best = i;
                bestMask = mask;
                if (count == 1) break;
            }
        }
        if (best < 0) {
            solutions.add(state.g.clone());
            return;
        }
        for (int digit = 1; digit <= 9 && solutions.size() < 2 && !counter.exceeded; digit++) {
            if ((bestMask & (1 << digit)) == 0) continue;
            SudokuState child = state.copy();
            if (child.assign(best, digit)) searchSudoku(child, solutions, budget, counter);
        }
    }

    // ------------------------------------------------------------------ Lights Out

    private static PuzzleSolution solveLightsOut(PuzzleBoard board, PuzzleBudget budget) {
        int rows = board.rows();
        int cols = board.cols();
        int n = rows * cols;
        int[] initial = new int[n];
        for (int i = 0; i < n; i++) {
            PuzzleCell c = board.cell(i);
            if (!c.visible() || c.flagged()) {
                return simple(PuzzleKind.LIGHTS_OUT, PuzzleStatus.UNSUPPORTED, "lights-requires-fully-visible-board");
            }
            if (c.value() != 0 && c.value() != 1) {
                return simple(PuzzleKind.LIGHTS_OUT, PuzzleStatus.UNSUPPORTED, "lights-value-not-binary");
            }
            initial[i] = c.value();
        }
        // Equation per output light: XOR of presses at self + orthogonal neighbors = initial.
        BitSet[] mat = new BitSet[n];
        for (int eq = 0; eq < n; eq++) {
            mat[eq] = new BitSet(n + 1);
            int r = eq / cols;
            int c = eq % cols;
            int[][] around = {{0, 0}, {-1, 0}, {1, 0}, {0, -1}, {0, 1}};
            for (int[] d : around) {
                int pr = r + d[0];
                int pc = c + d[1];
                if (pr < 0 || pr >= rows || pc < 0 || pc >= cols) continue;
                mat[eq].set(pr * cols + pc);
            }
            if (initial[eq] == 1) mat[eq].set(n);
        }
        Counter counter = new Counter();
        int[] pivotCols = new int[n];
        Arrays.fill(pivotCols, -1);
        int[] pivotRowForCol = new int[n];
        Arrays.fill(pivotRowForCol, -1);
        int rank = 0;
        for (int col = 0; col < n; col++) {
            if (!counter.tick(budget)) {
                return simple(PuzzleKind.LIGHTS_OUT, PuzzleStatus.UNRESOLVED, "gaussian-budget-exhausted");
            }
            int pivot = -1;
            for (int r = rank; r < n; r++) {
                if (mat[r].get(col)) {
                    pivot = r;
                    break;
                }
            }
            if (pivot < 0) continue;
            BitSet temp = mat[rank];
            mat[rank] = mat[pivot];
            mat[pivot] = temp;
            for (int r = 0; r < n; r++) {
                if (r != rank && mat[r].get(col)) mat[r].xor(mat[rank]);
            }
            pivotCols[rank] = col;
            pivotRowForCol[col] = rank;
            rank++;
        }
        // RREF inconsistency: a zero-coefficient row with RHS 1.
        for (int r = rank; r < n; r++) {
            if (mat[r].get(n)) {
                return new PuzzleSolution(PuzzleKind.LIGHTS_OUT, PuzzleStatus.NO_SOLUTION, List.of(), List.of(),
                        PuzzleProof.of(PuzzleProofKind.GF2_GAUSSIAN_ELIMINATION, true, false,
                                "rank=" + rank, "inconsistent-row=true", "RHS1-with-zero-coefficients"),
                        "lights-equations-inconsistent");
            }
        }
        boolean[] particular = new boolean[n];
        for (int r = 0; r < rank; r++) particular[pivotCols[r]] = mat[r].get(n);
        List<Integer> freeCols = new ArrayList<>();
        for (int c = 0; c < n; c++) if (pivotRowForCol[c] < 0) freeCols.add(c);
        int nullity = freeCols.size();
        List<boolean[]> basis = new ArrayList<>();
        for (int free : freeCols) {
            boolean[] vec = new boolean[n];
            vec[free] = true;
            for (int r = 0; r < rank; r++) {
                if (mat[r].get(free)) vec[pivotCols[r]] = true;
            }
            basis.add(vec);
        }
        boolean[] chosen = particular;
        boolean unique = nullity == 0;
        if (!unique) {
            long solutionCount = nullity >= 63 ? Long.MAX_VALUE : (1L << nullity);
            if (solutionCount > budget.maxBranches() || solutionCount > budget.maxSearchNodes()) {
                return simple(PuzzleKind.LIGHTS_OUT, PuzzleStatus.UNRESOLVED, "minimum-enumeration-budget-exhausted");
            }
            int bestWeight = weight(particular);
            chosen = particular.clone();
            for (long mask = 1L; mask < solutionCount; mask++) {
                if (!counter.tick(budget)) {
                    return simple(PuzzleKind.LIGHTS_OUT, PuzzleStatus.UNRESOLVED, "minimum-enumeration-budget-exhausted");
                }
                boolean[] candidate = particular.clone();
                for (int bit = 0; bit < nullity; bit++) {
                    if ((mask & (1L << bit)) != 0) xor(candidate, basis.get(bit));
                }
                int w = weight(candidate);
                if (w < bestWeight || (w == bestWeight && lexicographicallyLess(candidate, chosen))) {
                    bestWeight = w;
                    chosen = candidate;
                }
            }
        }
        List<PuzzleMove> moves = new ArrayList<>();
        for (int i = 0; i < n; i++) if (chosen[i]) moves.add(PuzzleMove.toggle(i / cols, i % cols));
        List<PuzzleHint> hints = new ArrayList<>();
        PuzzleProofKind proofKind = unique ? PuzzleProofKind.GF2_GAUSSIAN_ELIMINATION
                : PuzzleProofKind.MINIMUM_WEIGHT_ENUMERATION;
        for (PuzzleMove move : moves) {
            PuzzleProof proof = unique
                    ? PuzzleProof.of(PuzzleProofKind.GF2_GAUSSIAN_ELIMINATION, true, true,
                            "unique-solution=true", "rank=" + rank, "nullity=0", "press-variable=1")
                    : PuzzleProof.of(PuzzleProofKind.MINIMUM_WEIGHT_ENUMERATION, true, false,
                            "valid-gf2-solution=true", "minimum-weight=" + weight(chosen),
                            "solution-space-dimension=" + nullity, "not-unique-optional");
            hints.add(PuzzleHint.of(PuzzleHintKind.TOGGLE, move, proof));
        }
        if (unique) {
            return new PuzzleSolution(PuzzleKind.LIGHTS_OUT, PuzzleStatus.SOLVED, hints, moves,
                    PuzzleProof.of(PuzzleProofKind.GF2_GAUSSIAN_ELIMINATION, true, true,
                            "rank=" + rank, "nullity=0", "consistent=true", "press-count=" + moves.size(),
                            "self-plus-orthogonal-toggle=true"),
                    "unique-lights-solution-from-gf2-equations");
        }
        return new PuzzleSolution(PuzzleKind.LIGHTS_OUT, PuzzleStatus.AMBIGUOUS, hints, moves,
                PuzzleProof.of(proofKind, true, false,
                        "rank=" + rank, "nullity=" + nullity, "solution-count=" + (1L << nullity),
                        "minimum-weight=" + weight(chosen), "enumerated-all-solutions=true",
                        "self-plus-orthogonal-toggle=true"),
                "multiple-lights-solutions-one-minimal-optional");
    }

    private static int weight(boolean[] values) {
        int count = 0;
        for (boolean v : values) if (v) count++;
        return count;
    }

    private static void xor(boolean[] target, boolean[] basis) {
        for (int i = 0; i < target.length; i++) target[i] ^= basis[i];
    }

    private static boolean lexicographicallyLess(boolean[] candidate, boolean[] current) {
        for (int i = 0; i < candidate.length; i++) {
            if (candidate[i] != current[i]) return !candidate[i] && current[i];
        }
        return false;
    }
}
