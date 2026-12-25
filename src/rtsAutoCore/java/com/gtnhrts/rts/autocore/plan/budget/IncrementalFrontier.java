package com.gtnhrts.rts.autocore.plan.budget;

import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;

/**
 * Single-attempt best-first frontier. Ordering is the caller-supplied node comparator followed by
 * the strictly increasing insertion sequence, giving deterministic stable ties. Nodes are not
 * copied or pre-expanded; clear only discards pending work and never resets the sequence.
 */
public final class IncrementalFrontier<N> {

    public record Item<N>(N node, int depth, long sequence) {
        public Item {
            Objects.requireNonNull(node, "node");
            if (depth < 0 || sequence < 0) {
                throw new IllegalArgumentException("depth/sequence must be >= 0");
            }
        }
    }

    private final Comparator<N> comparator;
    private final PriorityQueue<Item<N>> queue;
    private long nextSequence;

    public IncrementalFrontier(Comparator<N> comparator) {
        this.comparator = Objects.requireNonNull(comparator, "comparator");
        this.queue = new PriorityQueue<>((left, right) -> {
            int byNode = comparator.compare(left.node, right.node);
            return byNode != 0 ? byNode : Long.compare(left.sequence, right.sequence);
        });
    }

    public void push(N node, int depth) {
        Objects.requireNonNull(node, "node");
        if (depth < 0) {
            throw new IllegalArgumentException("depth must be >= 0");
        }
        if (nextSequence == Long.MAX_VALUE) {
            throw new IllegalStateException("frontier sequence exhausted");
        }
        queue.add(new Item<>(node, depth, nextSequence++));
    }

    public Optional<Item<N>> poll() {
        return Optional.ofNullable(queue.poll());
    }

    public Optional<Item<N>> peek() {
        return Optional.ofNullable(queue.peek());
    }

    public int size() {
        return queue.size();
    }

    public boolean isEmpty() {
        return queue.isEmpty();
    }

    public void clear() {
        queue.clear();
    }
}
