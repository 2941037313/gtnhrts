package com.gtnhrts.rts.addons.quest;

import java.util.List;
import java.util.Objects;

/** Immutable task view addressed by unique ID; title is display-only and never used as lookup key. */
public record QuestTaskView(String id, String chapterId, String title, QuestTaskState state,
        List<QuestCheck> checks, List<QuestRequirement> requirements, List<QuestReward> rewards,
        List<QuestCheckbox> checkboxes) {
    public QuestTaskView {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("task id required");
        if (chapterId == null || chapterId.isBlank()) throw new IllegalArgumentException("chapterId required");
        if (title == null) title = "";
        Objects.requireNonNull(state, "state");
        checks = List.copyOf(Objects.requireNonNull(checks, "checks"));
        requirements = List.copyOf(Objects.requireNonNull(requirements, "requirements"));
        rewards = List.copyOf(Objects.requireNonNull(rewards, "rewards"));
        checkboxes = List.copyOf(Objects.requireNonNull(checkboxes, "checkboxes"));
    }

    public boolean detectSatisfied() {
        return state == QuestTaskState.READY_TO_CLAIM || state == QuestTaskState.COMPLETED
                || state == QuestTaskState.REWARDED;
    }
}
