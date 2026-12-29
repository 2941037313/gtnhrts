package com.gtnhrts.production.execution;

import java.util.ArrayList;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

/** Cache only intrinsic stack properties. Protection belongs to the player and is always checked live. */
final class HazardScan<S> {
    private record Slot<S>(S identity, S copy, boolean hazardous) {}
    private final ArrayList<Slot<S>> slots = new ArrayList<>();
    private final Function<S, S> copy;
    private final BiPredicate<S, S> same;
    private final Predicate<S> hazardous;
    private long revision;

    HazardScan(Function<S, S> copy, BiPredicate<S, S> same, Predicate<S> hazardous) {
        this.copy = copy;
        this.same = same;
        this.hazardous = hazardous;
    }

    long revision() { return revision; }

    void scan(S[] live) {
        if (slots.size() != live.length) {
            slots.clear();
            for (int i = 0; i < live.length; i++) slots.add(null);
            revision++;
        }
        for (int i = 0; i < live.length; i++) {
            S stack = live[i];
            Slot<S> old = slots.get(i);
            if (stack == null ? old == null : old != null && stack == old.identity && same.test(old.copy, stack))
                continue;
            slots.set(i, stack == null ? null : new Slot<>(stack, copy.apply(stack), hazardous.test(stack)));
            revision++;
        }
    }

    boolean hazardous(int index) {
        var slot = slots.get(index);
        return slot != null && slot.hazardous;
    }
}
