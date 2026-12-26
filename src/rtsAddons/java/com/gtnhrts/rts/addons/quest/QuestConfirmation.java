package com.gtnhrts.rts.addons.quest;

/** Explicit confirmation callback; no default approval. Required for every submit/checkbox/reward. */
@FunctionalInterface
public interface QuestConfirmation {
    boolean confirm(Request request);

    enum Action {
        SUBMIT,
        SET_CHECKBOX,
        CLAIM_REWARD
    }

    record Request(Action action, String requestId, String taskId, QuestSubmissionPlan plan, String checkboxId,
            Boolean desiredCheckbox, String rewardId) {
    }

    static Request submit(QuestSubmissionPlan plan) {
        return new Request(Action.SUBMIT, plan.requestId(), plan.taskId(), plan, null, null, null);
    }

    static Request checkbox(String requestId, String taskId, String checkboxId, boolean desired) {
        return new Request(Action.SET_CHECKBOX, requestId, taskId, null, checkboxId, desired, null);
    }

    static Request reward(String requestId, String taskId, String rewardId) {
        return new Request(Action.CLAIM_REWARD, requestId, taskId, null, null, null, rewardId);
    }
}
