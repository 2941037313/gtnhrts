package com.gtnhrts.rts.addons.quest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Read-only book projection; duplicate chapter/task IDs are rejected (lookup is ID-only). */
public record QuestBookView(QuestAvailability availability, String revision, List<QuestChapter> chapters,
        List<QuestTaskView> tasks) {
    public QuestBookView {
        Objects.requireNonNull(availability, "availability");
        if (revision == null) revision = "";
        chapters = List.copyOf(Objects.requireNonNull(chapters, "chapters"));
        tasks = List.copyOf(Objects.requireNonNull(tasks, "tasks"));
        java.util.HashSet<String> chapterIds = new java.util.HashSet<>();
        for (QuestChapter chapter : chapters) {
            if (!chapterIds.add(chapter.id())) throw new IllegalArgumentException("duplicate chapter id");
        }
        LinkedHashMap<String, QuestTaskView> unique = new LinkedHashMap<>();
        for (QuestTaskView task : tasks) {
            Objects.requireNonNull(task, "task");
            if (unique.putIfAbsent(task.id(), task) != null) throw new IllegalArgumentException("duplicate task id");
        }
        for (QuestChapter chapter : chapters) {
            for (String taskId : chapter.taskIds()) {
                QuestTaskView task = unique.get(taskId);
                if (task == null || !task.chapterId().equals(chapter.id())) {
                    throw new IllegalArgumentException("chapter task reference missing or wrong chapter");
                }
            }
        }
    }

    public static QuestBookView unavailable(QuestAvailability availability, String revision) {
        return new QuestBookView(availability, revision, List.of(), List.of());
    }

    public Map<String, QuestTaskView> byId() {
        LinkedHashMap<String, QuestTaskView> map = new LinkedHashMap<>();
        for (QuestTaskView task : tasks) map.put(task.id(), task);
        return java.util.Collections.unmodifiableMap(map);
    }

    public List<QuestTaskView> taskCandidates(String title) {
        List<QuestTaskView> out = new ArrayList<>();
        for (QuestTaskView task : tasks) if (task.title().equals(title)) out.add(task);
        return List.copyOf(out);
    }
}
