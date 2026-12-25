package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.ui.PageId;
import java.util.Objects;

/** Immutable scroll snapshot clamped to [0, max(0, content - viewport)]. */
public record ScrollState(PageId page, String regionId, int offset, int maxOffset, int viewport, int content) {
    public ScrollState {
        Objects.requireNonNull(page, "page"); Objects.requireNonNull(regionId, "regionId");
        if (regionId.isEmpty() || viewport < 0 || content < 0) throw new IllegalArgumentException("scroll dimensions invalid");
        int max = Math.max(0, content - viewport);
        if (maxOffset != max || offset < 0 || offset > maxOffset) throw new IllegalArgumentException("scroll offset/max invalid");
    }
}
