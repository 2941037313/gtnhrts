package com.gtnhrts.rts.addons.crops.driver;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Stateless deterministic queue view: ready fields first, plan priority then earliest ready then fieldId. */
public final class FieldQueue {
    public record Work(String fieldId, int priority, int sequence, long readyAtTick) {
        public Work {
            Objects.requireNonNull(fieldId, "fieldId");
            if (fieldId.isBlank() || priority < 0 || sequence < 0 || readyAtTick < 0) {
                throw new IllegalArgumentException("invalid field work");
            }
        }
    }

    private static final Comparator<Work> READY_ORDER = Comparator.comparingInt(Work::priority)
            .thenComparingInt(Work::sequence).thenComparing(Work::fieldId);

    private FieldQueue() {
    }

    public static Optional<Work> nextReady(List<Work> works, Set<String> occupied, long tick) {
        Objects.requireNonNull(works, "works");
        Objects.requireNonNull(occupied, "occupied");
        if (tick < 0) throw new IllegalArgumentException("tick must be >= 0");
        return works.stream().filter(Objects::nonNull).filter(work -> !occupied.contains(work.fieldId()))
                .filter(work -> work.readyAtTick() <= tick).sorted(READY_ORDER).findFirst();
    }

    public static List<Work> waiting(List<Work> works, Set<String> occupied, long tick) {
        if (tick < 0) throw new IllegalArgumentException("tick must be >= 0");
        List<Work> waiting = new ArrayList<>();
        for (Work work : works) {
            if (work != null && !occupied.contains(work.fieldId()) && work.readyAtTick() > tick) waiting.add(work);
        }
        waiting.sort(Comparator.comparingLong(Work::readyAtTick).thenComparing(READY_ORDER));
        return List.copyOf(waiting);
    }
}
