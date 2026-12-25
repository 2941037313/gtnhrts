package com.gtnhrts.rts.autocore.window;

import java.util.Objects;

/** Result of beginOpen; retryOpen is reserved for timeout retry decisions. */
public record WindowOpenDecision(WindowPhase phase, long openSeq, int attemptNumber, boolean retryOpen,
        String code, String messageKey) {
    public WindowOpenDecision {
        Objects.requireNonNull(phase, "phase");
        if (openSeq < 0L || attemptNumber < 0) throw new IllegalArgumentException("open decision");
        if (retryOpen && (code != null || phase != WindowPhase.OPENING)) throw new IllegalArgumentException("retryOpen");
    }
}
