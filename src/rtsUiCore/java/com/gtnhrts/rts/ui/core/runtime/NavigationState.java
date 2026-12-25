package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.ui.PageId;
import java.util.List;
import java.util.Objects;

/** Immutable route snapshot; current is null when no page is open. */
public record NavigationState(PageId current, List<PageId> backStack) {
    public NavigationState {
        backStack = List.copyOf(Objects.requireNonNull(backStack, "backStack"));
        for (PageId p : backStack) Objects.requireNonNull(p, "page");
    }
    public boolean hasPage() { return current != null; }
}
