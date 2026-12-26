package com.gtnhrts.rts.addons.quest;

import java.util.List;

/**
 * Executing seam for explicitly confirmed actions only. Adapter must be idempotent on requestId,
 * never auto-submit/claim/retry, and report partial/failure/unconfirmed honestly.
 */
public interface QuestActionPort {
    QuestActionReceipt submit(String requestId, String taskId, List<QuestSubmissionPlan.Consumption> consumption);

    QuestActionReceipt setCheckbox(String requestId, String taskId, String checkboxId, boolean desired);

    QuestActionReceipt claimReward(String requestId, String taskId, String rewardId);
}
