package com.gtnhrts.rts.automation.step1.order;

import java.util.List;

/**
 * World-scoped, read-only queue snapshot for W6/W7. It never exposes live window or port objects;
 * every field is derived from the current {@code TaskService} views plus the in-memory queue state
 * (resume requests, deferred pause/cancel, parked scenes). Rebuilt on every call.
 */
public record OrderQueueView(long tick, String activeTaskId, List<Entry> entries, boolean recovering,
        boolean blocked, String blockReason, String blockTaskId) {

    public OrderQueueView {
        activeTaskId = activeTaskId == null ? "" : activeTaskId;
        entries = entries == null ? List.of() : List.copyOf(entries);
        blockReason = blockReason == null ? "" : blockReason;
        blockTaskId = blockTaskId == null ? "" : blockTaskId;
    }

    /** True when the coordinator may promote an order on the next tick. */
    public boolean promotionAllowed() {
        return !blocked;
    }

    /** Earliest queue entry that is currently active, or empty. */
    public java.util.Optional<Entry> active() {
        for (Entry entry : entries) {
            if (entry.active()) return java.util.Optional.of(entry);
        }
        return java.util.Optional.empty();
    }

    /**
     * One craft order in root-queue order. {@code queuedDraft} marks DRAFT orders waiting behind an
     * active order; {@code resumePending} means an explicit "continue" was requested while another
     * order is active (or automation cannot run yet) and the task intentionally remains PAUSED.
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

        /** RECOVERING orders only support cancel/abandon (and re-ordering afterwards). */
        public boolean needsReview() {
            return recovering;
        }

        /** True while a pause request is still draining the workbench scene safely. */
        public boolean pausing() {
            return pauseRequested;
        }

        /** True while a cancel request is still draining the workbench scene safely. */
        public boolean cancelling() {
            return cancelRequested;
        }

        public boolean resumeRequested() {
            return resumePending;
        }
    }
}
