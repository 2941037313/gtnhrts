package com.gtnhrts.rts.addons.quest;

import java.util.List;
import java.util.Objects;

public record QuestChapter(String id, String title, List<String> taskIds) {
    public QuestChapter {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("chapter id required");
        if (title == null) title = "";
        taskIds = List.copyOf(Objects.requireNonNull(taskIds, "taskIds"));
    }
}
