package com.gtnhrts.rts.architect.select;

import java.util.Objects;

/** Immutable read model for P112/P113/P103; contains only selection facts, never world/plan/task. */
public record SelectionSnapshot(SelectionTool tool, SelectionState state, SelectionBox box,
        SelectionRegion region, LayerSelection layers, SelectionClip clip, SelectionPin pin, int dimension,
        long worldRevision, long observedAtTick) {
    public SelectionSnapshot {
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(layers, "layers");
        if (dimension < 0 || worldRevision < -1L || observedAtTick < -1L) {
            throw new IllegalArgumentException("invalid selection snapshot revision");
        }
        if (box != null && region != null) {
            throw new IllegalArgumentException("snapshot carries either box or region, not both");
        }
        if (pin != null && pin.tool() != tool) {
            throw new IllegalArgumentException("pin belongs to another tool and is not current");
        }
        if ((state == SelectionState.STALE || (clip != null && clip.stale()))
                && state != SelectionState.STALE && state != SelectionState.IDLE) {
            // stale clips may carry any non-picking state; kept as data, callers must inspect stale().
        }
    }

    public boolean hasSelection() {
        return box != null || region != null;
    }

    public boolean stale() {
        return state == SelectionState.STALE || (clip != null && clip.stale());
    }

    public boolean empty() {
        return clip == null || clip.empty();
    }
}
