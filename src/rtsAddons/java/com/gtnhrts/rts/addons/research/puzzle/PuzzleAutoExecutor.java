package com.gtnhrts.rts.addons.research.puzzle;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Synchronous optional executor: only proved hints, explicit per-step confirmation, one interaction,
 * fresh readback after every step, and stop on any player/window/board inconsistency. No threads.
 */
public final class PuzzleAutoExecutor {
    public static final int MAX_STEPS = 256;

    private PuzzleAutoExecutor() {
    }

    public static PuzzleAutoResult execute(PuzzleBoardReader reader, PuzzleInteractionPort interaction,
            PuzzleConfirmation confirmation, PuzzleBudget budget) {
        Objects.requireNonNull(reader, "reader");
        Objects.requireNonNull(interaction, "interaction");
        Objects.requireNonNull(confirmation, "confirmation");
        Objects.requireNonNull(budget, "budget");
        Optional<PuzzleReadback> first = reader.readCurrentBoard();
        if (first.isEmpty()) return result(PuzzleAutoStopReason.NO_BOARD, List.of(), null, null);
        PuzzleReadback current = first.get();
        List<PuzzleMove> performed = new ArrayList<>();
        PuzzleSolution last = null;
        while (true) {
            if (budget.expired()) return result(PuzzleAutoStopReason.NO_PROOF, performed, current.board(), last);
            if (performed.size() >= MAX_STEPS) {
                return result(PuzzleAutoStopReason.STEP_LIMIT, performed, current.board(), last);
            }
            PuzzleSolution solution = PuzzleSolver.solve(current.board(), budget);
            last = solution;
            if (solution.status() == PuzzleStatus.SOLVED && solution.hints().isEmpty()) {
                return result(PuzzleAutoStopReason.COMPLETED, performed, current.board(), solution);
            }
            if (!solution.autoEligible()) {
                return result(PuzzleAutoStopReason.NO_PROOF, performed, current.board(), solution);
            }
            PuzzleHint hint = solution.hints().get(0);
            if (hint.move().kind() != current.board().kind()) {
                return result(PuzzleAutoStopReason.NO_PROOF, performed, current.board(), solution);
            }
            if (!confirmation.confirm(current.board(), hint)) {
                return result(PuzzleAutoStopReason.NOT_CONFIRMED, performed, current.board(), solution);
            }
            if (!interaction.perform(hint.move())) {
                return result(PuzzleAutoStopReason.INTERACTION_REJECTED, performed, current.board(), solution);
            }
            Optional<PuzzleReadback> reread = reader.readCurrentBoard();
            if (reread.isEmpty()) {
                return result(PuzzleAutoStopReason.WINDOW_CLOSED, performed, current.board(), solution);
            }
            PuzzleReadback next = reread.get();
            if (!sameSession(current, next)) {
                return result(PuzzleAutoStopReason.PLAYER_OR_WINDOW_CHANGED, performed, current.board(), solution);
            }
            PuzzleBoard before = current.board();
            PuzzleBoard after = next.board();
            if (after.equals(before)) {
                return result(PuzzleAutoStopReason.BOARD_UNCHANGED, performed, before, solution);
            }
            if (!sameShape(before, after) || !expectedTransition(before, after, hint.move())) {
                return result(PuzzleAutoStopReason.BOARD_INCONSISTENT, performed, after, solution);
            }
            performed.add(hint.move());
            current = next;
        }
    }

    private static PuzzleAutoResult result(PuzzleAutoStopReason reason, List<PuzzleMove> performed,
            PuzzleBoard board, PuzzleSolution solution) {
        return new PuzzleAutoResult(reason, performed.size(), performed, board, solution);
    }

    private static boolean sameSession(PuzzleReadback a, PuzzleReadback b) {
        return a.windowId().equals(b.windowId()) && a.windowGeneration() == b.windowGeneration()
                && a.playerGeneration() == b.playerGeneration();
    }

    private static boolean sameShape(PuzzleBoard a, PuzzleBoard b) {
        return a.kind() == b.kind() && a.rows() == b.rows() && a.cols() == b.cols()
                && a.rulesetVersion() == b.rulesetVersion();
    }

    private static boolean expectedTransition(PuzzleBoard before, PuzzleBoard after, PuzzleMove move) {
        return switch (before.kind()) {
            case MINESWEEPER -> mineTransition(before, after, move);
            case SUDOKU -> sudokuTransition(before, after, move);
            case LIGHTS_OUT -> lightsTransition(before, after, move);
        };
    }

    private static boolean mineTransition(PuzzleBoard before, PuzzleBoard after, PuzzleMove move) {
        if (move.kind() != PuzzleKind.MINESWEEPER) return false;
        int target = move.row() * before.cols() + move.col();
        if (target < 0 || target >= before.cells().size()) return false;
        PuzzleCell targetBefore = before.cell(target);
        if (targetBefore.visible()) return false;
        if (move.action() == PuzzleAction.FLAG) {
            for (int i = 0; i < before.cells().size(); i++) {
                PuzzleCell b = before.cell(i);
                PuzzleCell a = after.cell(i);
                if (i == target) {
                    if (a.visible() || a.value() != -1 || !a.flagged()) return false;
                } else if (!a.equals(b)) {
                    return false;
                }
            }
            return true;
        }
        if (move.action() != PuzzleAction.REVEAL || targetBefore.flagged()) return false;
        for (int i = 0; i < before.cells().size(); i++) {
            PuzzleCell b = before.cell(i);
            PuzzleCell a = after.cell(i);
            if (b.visible()) {
                if (!a.equals(b)) return false;
            } else if (i == target) {
                if (!a.visible() || a.flagged() || a.value() < 0 || a.value() > 8) return false;
            } else if (a.visible()) {
                if (b.flagged() || a.flagged() || a.value() < 0 || a.value() > 8) return false;
            } else if (a.flagged() != b.flagged() || a.value() != -1) {
                return false;
            }
        }
        return true;
    }

    private static boolean sudokuTransition(PuzzleBoard before, PuzzleBoard after, PuzzleMove move) {
        if (move.kind() != PuzzleKind.SUDOKU || move.action() != PuzzleAction.PLACE_DIGIT) return false;
        int target = move.row() * 9 + move.col();
        for (int i = 0; i < 81; i++) {
            PuzzleCell b = before.cell(i);
            PuzzleCell a = after.cell(i);
            if (b.flagged() || a.flagged() || !a.visible()) return false;
            if (i == target) {
                if (!b.visible() || b.value() != 0 || a.value() != move.digit()) return false;
            } else if (!a.equals(b)) {
                return false;
            }
        }
        int r = move.row();
        int c = move.col();
        for (int k = 0; k < 9; k++) {
            if (k != c && after.cell(r, k).value() == move.digit()) return false;
            if (k != r && after.cell(k, c).value() == move.digit()) return false;
        }
        int startR = (r / 3) * 3;
        int startC = (c / 3) * 3;
        for (int rr = startR; rr < startR + 3; rr++) {
            for (int cc = startC; cc < startC + 3; cc++) {
                if ((rr != r || cc != c) && after.cell(rr, cc).value() == move.digit()) return false;
            }
        }
        return true;
    }

    private static boolean lightsTransition(PuzzleBoard before, PuzzleBoard after, PuzzleMove move) {
        if (move.kind() != PuzzleKind.LIGHTS_OUT || move.action() != PuzzleAction.TOGGLE) return false;
        int rows = before.rows();
        int cols = before.cols();
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                PuzzleCell b = before.cell(r, c);
                PuzzleCell a = after.cell(r, c);
                if (!a.visible() || a.flagged() || b.flagged()) return false;
                boolean toggled = (Math.abs(r - move.row()) + Math.abs(c - move.col())) <= 1;
                int expected = toggled ? 1 - b.value() : b.value();
                if (a.value() != expected || expected < 0 || expected > 1) return false;
            }
        }
        return true;
    }
}
