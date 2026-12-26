package com.gtnhrts.rts.addons.quest;

import java.util.List;

/** Immutable submission evidence; success requires action CONFIRMED and an independent readback. */
public record QuestSubmissionReceipt(String requestId, String taskId, Outcome outcome,
        QuestSubmissionPlan plan, QuestActionReceipt action, QuestAvailability readbackAvailability,
        QuestTaskView readbackTask, String reasonKey, List<String> evidence) {
    public enum Outcome {
        CONFIRMED,
        PARTIAL,
        FAILED,
        UNCONFIRMED,
        NOT_EXECUTED,
        NOT_CONFIRMED,
        DUPLICATE_REQUEST,
        STALE_PREVIEW
    }

    public QuestSubmissionReceipt {
        evidence = List.copyOf(evidence);
    }

    public boolean confirmed() {
        return outcome == Outcome.CONFIRMED;
    }
}
