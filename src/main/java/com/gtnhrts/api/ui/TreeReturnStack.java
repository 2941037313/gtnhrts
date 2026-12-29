package com.gtnhrts.api.ui;

import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.ui.planner.RtsTreeLayout.Viewport;

import java.util.ArrayDeque;
import java.util.Set;

/** 只保留草稿本身。订单在返回时按 ID 查找，避免复活已完成或移除的订单。 */
public final class TreeReturnStack<T> {
    public static final int LIMIT = 16;
    public record Frame<T>(String orderId, QueueEntry draft, boolean history, boolean missingOnly,
                           Set<String> folded, Viewport.State viewport, T context) {
        public QueueEntry resolve(ProductionQueue queue) {
            return orderId == null ? draft : queue.findByEntryId(orderId);
        }
    }

    private final ArrayDeque<Frame<T>> frames = new ArrayDeque<>();
    private RecipeTreeSelection owner = RecipeTreeSelection.current();

    public void clear() {
        frames.clear();
        owner = RecipeTreeSelection.current();
    }

    public void push(QueueEntry row, boolean queued, boolean history, boolean missingOnly,
                     Set<String> folded, Viewport.State viewport, T context) {
        if (owner != RecipeTreeSelection.current()) clear();
        if (frames.size() == LIMIT) frames.removeLast();
        frames.push(new Frame<>(queued ? row.entryId : null, queued ? null : row, history, missingOnly,
                Set.copyOf(folded), viewport, context));
    }

    public Frame<T> peek(ProductionQueue queue) {
        if (owner != RecipeTreeSelection.current()) clear();
        while (!frames.isEmpty() && frames.peek().resolve(queue) == null) frames.pop();
        return frames.peek();
    }

    public Frame<T> pop(ProductionQueue queue) {
        return peek(queue) == null ? null : frames.pop();
    }
}
