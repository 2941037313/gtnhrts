package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.ui.PageId;
import java.util.Objects;

/** Page registration record; parent is optional and order is the stable menu order. */
public record PageDescriptor(PageId page, String titleKey, PageId parent, int order, boolean defaultPage) {
    public PageDescriptor {
        Objects.requireNonNull(page, "page");
        Objects.requireNonNull(titleKey, "titleKey");
        if (titleKey.isEmpty()) {
            throw new IllegalArgumentException("titleKey must not be empty");
        }
    }
}
