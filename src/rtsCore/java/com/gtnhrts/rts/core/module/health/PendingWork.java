package com.gtnhrts.rts.core.module.health;

/** Read-only pending work counts for a module; never pre-deducts or replays. */
public record PendingWork(long nonTerminalTasks, long intents, long inFlightInstructions,
        long unconfirmedInstructions, long openWindows, long cursorHeld, long syntheticInputHeld) {
    public PendingWork {
        if (nonTerminalTasks < 0 || intents < 0 || inFlightInstructions < 0 || unconfirmedInstructions < 0
                || openWindows < 0 || cursorHeld < 0 || syntheticInputHeld < 0) {
            throw new IllegalArgumentException("pending work counts must be non-negative");
        }
    }
    public boolean hasAny() {
        return nonTerminalTasks > 0 || intents > 0 || inFlightInstructions > 0 || unconfirmedInstructions > 0
                || openWindows > 0 || cursorHeld > 0 || syntheticInputHeld > 0;
    }
    public boolean hasInFlight() {
        return intents > 0 || inFlightInstructions > 0 || unconfirmedInstructions > 0 || syntheticInputHeld > 0;
    }
    public boolean hasUnsafeUiState() { return openWindows > 0 || cursorHeld > 0 || syntheticInputHeld > 0; }
    public static PendingWork none() { return new PendingWork(0, 0, 0, 0, 0, 0, 0); }
}
