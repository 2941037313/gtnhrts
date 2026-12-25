package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Comparator;
import java.util.PriorityQueue;

/** Binary heap ordered only by WireTieBreak; no hash/random iteration can affect routing. */
public final class WireSearchQueue {
    private final PriorityQueue<WireSearchState> queue;

    public WireSearchQueue(GridPos target, WireCostModel cost) {
        this.queue = new PriorityQueue<>(Comparator.comparing(
                (WireSearchState state) -> state, (a, b) -> WireTieBreak.compare(a, b, target, cost)));
    }

    public void offer(WireSearchState state) {
        queue.add(java.util.Objects.requireNonNull(state, "state"));
    }

    public WireSearchState poll() {
        return queue.poll();
    }

    public boolean isEmpty() {
        return queue.isEmpty();
    }

    public int size() {
        return queue.size();
    }
}
