package com.gtnhrts.rts.addons.quest;

import java.util.List;

/** Reward claim result; never generated automatically and never counts reward before readback. */
public record QuestRewardReceipt(String requestId, String taskId, String rewardId, Outcome outcome,
        QuestActionReceipt action, QuestReward readbackReward, QuestTaskView readbackTask,
        String reasonKey, List<String> evidence) {
    public enum Outcome {
        CONFIRMED,
        FAILED,
        UNCONFIRMED,
        NOT_CONFIRMED,
        ALREADY_CLAIMED,
        NOT_AVAILABLE,
        NOT_FOUND,
        NOT_EXECUTED,
        DUPLICATE_REQUEST,
        UNAVAILABLE
    }

    public QuestRewardReceipt {
        evidence = List.copyOf(evidence);
    }

    public boolean confirmed() {
        return outcome == Outcome.CONFIRMED;
    }
}
