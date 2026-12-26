package com.gtnhrts.rts.addons.quest;

import java.util.List;
import java.util.Objects;

/** Receipt returned by the executing adapter; accepted/CONFIRMED still requires independent readback. */
public record QuestActionReceipt(String requestId, Outcome outcome, List<Step> steps, String detail) {
    public enum Outcome {
        CONFIRMED,
        PARTIAL,
        FAILED,
        REJECTED,
        UNCONFIRMED
    }

    public record Step(String stepId, String description, boolean confirmed, boolean irreversible) {
        public Step {
            if (stepId == null || stepId.isBlank()) throw new IllegalArgumentException("stepId required");
        }
    }

    public QuestActionReceipt {
        if (requestId == null || requestId.isBlank()) throw new IllegalArgumentException("requestId required");
        Objects.requireNonNull(outcome, "outcome");
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
        if (detail == null) detail = "";
    }
}
