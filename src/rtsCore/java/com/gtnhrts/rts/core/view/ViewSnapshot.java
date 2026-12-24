package com.gtnhrts.rts.core.view;

import com.gtnhrts.rts.core.event.EventCodes;

/** Immutable read-only view value at a positive revision and non-negative tick. */
public record ViewSnapshot<T>(ViewKey key, long revision, long tick, T value) {

    public ViewSnapshot {
        if (key == null || value == null) {
            throw new IllegalArgumentException(EventCodes.INVALID_EVENT + " view key/value must not be null");
        }
        if (revision < 1L || tick < 0L) {
            throw new IllegalArgumentException(EventCodes.INVALID_EVENT + " invalid view revision/tick");
        }
    }
}
