package com.gtnhrts.rts.addons.research.thaum;

import java.util.Objects;

/** Result of the read-only observation source; only READY carries a usable observation. */
public record ResearchReadResult(Status status, ResearchObservation observation, String messageKey) {
    public enum Status {
        READY,
        DISABLED,
        NO_WINDOW,
        WRONG_SCREEN,
        UI_BUSY,
        UNSUPPORTED_VERSION,
        UNREADABLE
    }

    public ResearchReadResult {
        Objects.requireNonNull(status, "status");
        messageKey = messageKey == null ? "" : messageKey;
        if (status == Status.READY) {
            if (observation == null) throw new IllegalArgumentException("READY result needs an observation");
        } else {
            if (observation != null) throw new IllegalArgumentException("unavailable result must not carry an observation");
            if (messageKey.isBlank()) throw new IllegalArgumentException("unavailable result needs a message key");
        }
    }

    public static ResearchReadResult ready(ResearchObservation observation) {
        return new ResearchReadResult(Status.READY, Objects.requireNonNull(observation, "observation"), "");
    }

    public static ResearchReadResult unavailable(Status status, String messageKey) {
        if (status == Status.READY) throw new IllegalArgumentException("unavailable status expected");
        return new ResearchReadResult(status, null, messageKey);
    }
}
