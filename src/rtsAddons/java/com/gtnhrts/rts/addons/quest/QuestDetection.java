package com.gtnhrts.rts.addons.quest;

import java.util.List;

/** Read-only detection result; SATISFIED is not a submission/reward receipt. */
public record QuestDetection(String taskId, Status status, QuestAvailability availability, String revision,
        QuestTaskView task, List<QuestCheck> checks, String detailKey) {
    public enum Status {
        SATISFIED,
        NEEDS_SUBMISSION,
        UNDETECTABLE,
        NOT_FOUND,
        UNAVAILABLE,
        UNSUPPORTED
    }

    public QuestDetection {
        checks = List.copyOf(checks);
    }
}
