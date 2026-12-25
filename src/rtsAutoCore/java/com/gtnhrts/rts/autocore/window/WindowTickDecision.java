package com.gtnhrts.rts.autocore.window;

import java.util.Objects;

/** Tick timeout/retry decision; retryOpen means P041 must send a new open with the reported openSeq. */
public record WindowTickDecision(WindowPhase phase, boolean retryOpen, long openSeq, String code, String messageKey) {
    public WindowTickDecision {
        Objects.requireNonNull(phase, "phase");
        if (openSeq < 0L) throw new IllegalArgumentException("openSeq");
        if (retryOpen && (phase != WindowPhase.OPENING || code != null)) throw new IllegalArgumentException("retryOpen");
    }
}
