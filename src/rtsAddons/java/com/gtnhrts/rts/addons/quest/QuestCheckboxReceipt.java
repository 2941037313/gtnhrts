package com.gtnhrts.rts.addons.quest;

import java.util.List;

/** Checkbox result requires action receipt plus readback showing the desired state. */
public record QuestCheckboxReceipt(String requestId, String taskId, String checkboxId, boolean desired,
        Outcome outcome, QuestActionReceipt action, QuestCheckbox readbackCheckbox,
        QuestTaskView readbackTask, String reasonKey, List<String> evidence) {
    public enum Outcome {
        CONFIRMED,
        UNCHANGED_AFTER_ACTION,
        ACTION_PARTIAL,
        FAILED,
        UNCONFIRMED,
        NOT_CONFIRMED,
        ALREADY_IN_STATE,
        NOT_EDITABLE,
        NOT_EXECUTED,
        DUPLICATE_REQUEST,
        UNAVAILABLE
    }

    public QuestCheckboxReceipt {
        evidence = List.copyOf(evidence);
    }

    public boolean confirmed() {
        return outcome == Outcome.CONFIRMED;
    }
}
