package com.gtnhrts.rts.addons.research.puzzle;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Stateless optional-addon facade. Research defaults OFF; disabled calls never touch the reader or
 * interaction, retain no puzzle board and start no background work. The host wires the actual
 * config value; no real config/P014 registration is performed by this package.
 */
public final class PuzzleService {
    public static final boolean DEFAULT_ENABLED = false;

    public enum State {
        DISABLED,
        NO_BOARD,
        READY
    }

    private final PuzzleBoardReader reader;
    private final boolean enabled;

    public PuzzleService(PuzzleBoardReader reader) {
        this(reader, DEFAULT_ENABLED);
    }

    public PuzzleService(PuzzleBoardReader reader, boolean enabled) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    public State state() {
        if (!enabled) return State.DISABLED;
        return reader.readCurrentBoard().isPresent() ? State.READY : State.NO_BOARD;
    }

    /** Empty for disabled/no supported puzzle; a present result always comes from a fresh read. */
    public Optional<PuzzleSolution> solveCurrent(PuzzleBudget budget) {
        Objects.requireNonNull(budget, "budget");
        if (!enabled) return Optional.empty();
        Optional<PuzzleReadback> read = reader.readCurrentBoard();
        return read.map(r -> PuzzleSolver.solve(r.board(), budget));
    }

    /** No confirmation/interaction occurs while disabled or no supported puzzle is open. */
    public PuzzleAutoResult autoExecute(PuzzleInteractionPort interaction, PuzzleConfirmation confirmation,
            PuzzleBudget budget) {
        Objects.requireNonNull(interaction, "interaction");
        Objects.requireNonNull(confirmation, "confirmation");
        Objects.requireNonNull(budget, "budget");
        if (!enabled) {
            return new PuzzleAutoResult(PuzzleAutoStopReason.NO_PROOF, 0, List.of(), null, null);
        }
        return PuzzleAutoExecutor.execute(reader, interaction, confirmation, budget);
    }
}
