package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import java.util.Objects;

/** Focusable item in one layer; bounds use virtual pixels only. */
public record FocusTarget(String id, PageId owner, boolean focusable, boolean textInput, Rect bounds) {
    public FocusTarget {
        Objects.requireNonNull(id, "id"); if (id.isEmpty()) throw new IllegalArgumentException("id");
        Objects.requireNonNull(owner, "owner"); Objects.requireNonNull(bounds, "bounds");
    }
}
