package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.ui.PageId;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Immutable per-page UI model: active tab, filters, collapsed sections and last focused target. */
public record PageState(PageId page, String activeTab, Map<String, String> filters, Set<String> collapsed, String focusedTargetId) {
    public PageState {
        Objects.requireNonNull(page); activeTab = activeTab == null ? "" : activeTab; focusedTargetId = focusedTargetId == null ? "" : focusedTargetId;
        filters = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(filters)));
        for (Map.Entry<String, String> e : filters.entrySet()) if (e.getKey() == null || e.getKey().isEmpty() || e.getValue() == null) throw new IllegalArgumentException("filter");
        collapsed = java.util.Collections.unmodifiableSet(new LinkedHashSet<>(Objects.requireNonNull(collapsed)));
        for (String c : collapsed) if (c == null || c.isEmpty()) throw new IllegalArgumentException("collapsed");
    }
    public static PageState defaults(PageId page) { return new PageState(page, "", Map.of(), Set.of(), ""); }
}
