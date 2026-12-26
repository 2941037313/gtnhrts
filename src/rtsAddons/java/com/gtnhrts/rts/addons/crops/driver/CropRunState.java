package com.gtnhrts.rts.addons.crops.driver;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable driver progress (not a C01 task state): completed plan-round indices and bounded counters. */
public record CropRunState(String planId, List<Integer> completedRounds, int replans, int noProgressRounds,
        long waitStartedTick, int generation) {
    public CropRunState {
        Objects.requireNonNull(planId, "planId");
        if (planId.isBlank()) throw new IllegalArgumentException("planId must not be blank");
        completedRounds = List.copyOf(Objects.requireNonNull(completedRounds, "completedRounds"));
        for (Integer index : completedRounds) {
            if (index == null || index < 0) throw new IllegalArgumentException("invalid completed round");
        }
        if (replans < 0 || noProgressRounds < 0 || waitStartedTick < 0 || generation < 0) {
            throw new IllegalArgumentException("run state counters must be >= 0");
        }
    }

    public static CropRunState initial(String planId) {
        return new CropRunState(planId, List.of(), 0, 0, 0L, 0);
    }

    public Set<Integer> completedSet() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(completedRounds));
    }

    public CropRunState completed(int roundIndex) {
        LinkedHashSet<Integer> next = new LinkedHashSet<>(completedRounds);
        if (!next.add(roundIndex)) return this;
        return new CropRunState(planId, List.copyOf(next), replans, noProgressRounds, 0L, generation + 1);
    }

    /** Only a confirmed round calls this; it resets both wait and no-progress counters. */
    public CropRunState confirmedRound(int roundIndex) {
        LinkedHashSet<Integer> next = new LinkedHashSet<>(completedRounds);
        if (!next.add(roundIndex)) return this;
        return new CropRunState(planId, List.copyOf(next), replans, 0, 0L, generation + 1);
    }

    public CropRunState replanned() {
        return new CropRunState(planId, completedRounds, replans + 1, noProgressRounds, 0L, generation + 1);
    }

    public CropRunState noProgress() {
        return new CropRunState(planId, completedRounds, replans, noProgressRounds + 1, 0L, generation + 1);
    }

    public CropRunState waitingSince(long tick) {
        if (tick < 0) throw new IllegalArgumentException("tick must be >= 0");
        return new CropRunState(planId, completedRounds, replans, noProgressRounds, tick, generation + 1);
    }

    public CropRunState resetWait() {
        return waitStartedTick == 0L ? this : new CropRunState(planId, completedRounds, replans, noProgressRounds, 0L,
                generation + 1);
    }
}
