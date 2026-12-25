package com.gtnhrts.rts.autocore.plan.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/** LIFO frontier with deterministic insertion order for equal work. */
public final class DepthFirstFrontier implements SearchFrontier {

    private final Deque<SearchNode> stack = new ArrayDeque<>();

    @Override
    public void push(SearchNode node) {
        stack.push(Objects.requireNonNull(node, "node"));
    }

    @Override
    public SearchNode poll() {
        return stack.isEmpty() ? null : stack.pop();
    }

    @Override
    public void clear() {
        stack.clear();
    }

    @Override
    public boolean isEmpty() {
        return stack.isEmpty();
    }
}
