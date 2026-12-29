package com.gtnhrts.rts.ui.page.tasks;

import java.util.List;
import java.util.Optional;

/**
 * UI-neutral, read-only projection of the step-1 craft order queue. It mirrors the queue runtime's
 * view (active/waiting/paused/resume-requested/RECOVERING, phase, failure and action flags) without
 * letting pages depend on automation classes. Every field comes from the source; pages never infer
 * order state from task rows alone.
 */
public record Step1OrderQueue(long tick, String activeTaskId, List<Entry> entries, boolean recovering,
        boolean blocked, String blockReason, String blockTaskId) {
    public Step1OrderQueue {
        activeTaskId = activeTaskId == null ? "" : activeTaskId;
        entries = entries == null ? List.of() : List.copyOf(entries);
        blockReason = blockReason == null ? "" : blockReason;
        blockTaskId = blockTaskId == null ? "" : blockTaskId;
    }

    public static Step1OrderQueue empty() {
        return new Step1OrderQueue(0L, "", List.of(), false, false, "", "");
    }

    public Optional<Entry> find(String taskId) {
        if (taskId == null || taskId.isBlank()) return Optional.empty();
        for (Entry entry : entries) if (entry.taskId().equals(taskId)) return Optional.of(entry);
        return Optional.empty();
    }

    public boolean isOrder(String taskId) {
        return find(taskId).isPresent();
    }

    /**
     * One craft order in root-queue order. {@code resumePending} means an explicit "continue" was
     * requested while the order stays PAUSED (waiting for the current active order); {@code
     * recovering} orders only allow cancel/abandon and a re-order afterwards.
     */
    public record Entry(String taskId, String recipeId, String goalKey, int quantity, int done,
            String state, long revision, boolean queuedDraft, boolean active, boolean resumePending,
            boolean pauseRequested, boolean cancelRequested, boolean parked, String parkReason,
            String phase, String failureCode, String failureMessageKey, String planId,
            boolean canPause, boolean canResume, boolean canCancel, boolean canAcknowledge,
            boolean recovering) {
        public Entry {
            taskId = taskId == null ? "" : taskId;
            recipeId = recipeId == null ? "" : recipeId;
            goalKey = goalKey == null ? "" : goalKey;
            state = state == null ? "" : state;
            parkReason = parkReason == null ? "" : parkReason;
            phase = phase == null ? "" : phase;
            failureCode = failureCode == null ? "" : failureCode;
            failureMessageKey = failureMessageKey == null ? "" : failureMessageKey;
            planId = planId == null ? "" : planId;
        }

        public boolean needsReview() { return recovering; }

        public boolean resumeRequested() { return resumePending; }
    }
}
