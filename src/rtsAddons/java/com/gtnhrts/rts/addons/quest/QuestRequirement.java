package com.gtnhrts.rts.addons.quest;

/** Required item/fluid for a task. Preview is computed from a fresh read, never deducted on read. */
public record QuestRequirement(ResourceKind kind, String key, long required) {
    public enum ResourceKind {
        ITEM,
        FLUID
    }

    public QuestRequirement {
        if (kind == null) throw new IllegalArgumentException("requirement kind required");
        if (key == null || key.isBlank()) throw new IllegalArgumentException("requirement key required");
        if (required < 0) throw new IllegalArgumentException("required must be >= 0");
    }
}
