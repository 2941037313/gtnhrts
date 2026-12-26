package com.gtnhrts.rts.addons.quest;

/** Reward display only; available/claimed comes from source, never automatically selected or claimed. */
public record QuestReward(String rewardId, String titleKey, QuestRequirement.ResourceKind kind, String key,
        long amount, boolean available, boolean claimed) {
    public QuestReward {
        if (rewardId == null || rewardId.isBlank()) throw new IllegalArgumentException("rewardId required");
        if (titleKey == null || titleKey.isBlank()) throw new IllegalArgumentException("titleKey required");
        if (kind == null) throw new IllegalArgumentException("reward kind required");
        if (key == null || key.isBlank()) throw new IllegalArgumentException("reward key required");
        if (amount < 0) throw new IllegalArgumentException("reward amount must be >= 0");
        if (claimed && !available) throw new IllegalArgumentException("claimed reward must be available");
    }
}
