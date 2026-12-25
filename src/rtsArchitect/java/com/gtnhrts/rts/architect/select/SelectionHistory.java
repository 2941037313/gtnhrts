package com.gtnhrts.rts.architect.select;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;

/**
 * Selection-only undo/redo (max 64 entries per side). Current is the last committed selection;
 * redo is cleared by any new distinct commit. Pins are deliberately not history entries.
 */
public final class SelectionHistory {
    public static final int MAX_ENTRIES = 64;

    public record Entry(SelectionBox box, SelectionRegion region, LayerSelection layers) {
        public Entry {
            if (box == null && region == null) {
                throw new IllegalArgumentException("history entry requires box or region");
            }
            if (box != null && region != null) {
                throw new IllegalArgumentException("history entry carries one selection shape");
            }
            Objects.requireNonNull(layers, "layers");
        }

        public static Entry box(SelectionBox box, LayerSelection layers) {
            return new Entry(Objects.requireNonNull(box, "box"), null, layers);
        }

        public static Entry region(SelectionRegion region, LayerSelection layers) {
            return new Entry(null, Objects.requireNonNull(region, "region"), layers);
        }
    }

    private final Deque<Entry> undo = new ArrayDeque<>();
    private final Deque<Entry> redo = new ArrayDeque<>();
    private Entry current;

    public synchronized Optional<Entry> current() {
        return Optional.ofNullable(current);
    }

    /** Records a committed result; identical consecutive snapshots are ignored. */
    public synchronized boolean commit(Entry next) {
        Objects.requireNonNull(next, "next");
        if (next.equals(current)) {
            return false;
        }
        if (current != null) {
            push(undo, current);
        }
        current = next;
        redo.clear();
        return true;
    }

    public synchronized Optional<Entry> undo() {
        if (undo.isEmpty()) {
            return Optional.empty();
        }
        if (current != null) {
            push(redo, current);
        }
        current = undo.removeLast();
        return Optional.of(current);
    }

    public synchronized Optional<Entry> redo() {
        if (redo.isEmpty()) {
            return Optional.empty();
        }
        if (current != null) {
            push(undo, current);
        }
        current = redo.removeLast();
        return Optional.of(current);
    }

    public synchronized void reset() {
        undo.clear();
        redo.clear();
        current = null;
    }

    /** Discards the current lineage and starts a fresh baseline (used after external/undo state set). */
    public synchronized void resetTo(Entry entry) {
        undo.clear();
        redo.clear();
        current = entry;
    }

    public synchronized int undoSize() {
        return undo.size();
    }

    public synchronized int redoSize() {
        return redo.size();
    }

    public synchronized boolean canUndo() {
        return !undo.isEmpty();
    }

    public synchronized boolean canRedo() {
        return !redo.isEmpty();
    }

    private static void push(Deque<Entry> stack, Entry entry) {
        if (stack.size() >= MAX_ENTRIES) {
            stack.removeFirst();
        }
        stack.addLast(entry);
    }
}
