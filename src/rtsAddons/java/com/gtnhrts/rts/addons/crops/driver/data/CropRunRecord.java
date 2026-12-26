package com.gtnhrts.rts.addons.crops.driver.data;

import java.util.List;
import java.util.Objects;

/** Versioned run record stored under modules/crops scope; never authoritative task/world state. */
public record CropRunRecord(int schemaVersion, String taskId, String planId, List<Integer> completedRounds,
        int replans, int noProgressRounds, long waitStartedTick, long updatedAtTick) {
    public CropRunRecord {
        if (schemaVersion < 1) throw new IllegalArgumentException("schemaVersion must be >= 1");
        if (taskId == null || taskId.isBlank() || taskId.length() > 128 || planId == null || planId.isBlank()
                || planId.length() > 128) throw new IllegalArgumentException("invalid record identity");
        completedRounds = List.copyOf(Objects.requireNonNull(completedRounds, "completedRounds"));
        for (Integer index : completedRounds) {
            if (index == null || index < 0) throw new IllegalArgumentException("invalid completed round");
        }
        if (replans < 0 || noProgressRounds < 0 || waitStartedTick < 0 || updatedAtTick < 0) {
            throw new IllegalArgumentException("record counters must be >= 0");
        }
    }
}
