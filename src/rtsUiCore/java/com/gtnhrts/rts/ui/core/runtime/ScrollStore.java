package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.ui.PageId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Scroll offsets by (page, region); shrinking content/viewport immediately reclamps offsets. */
public final class ScrollStore {
    private final Map<String, ScrollState> states = new LinkedHashMap<>();
    private static String key(PageId p, String r) { return p.value() + "\u0000" + r; }
    public ScrollState measure(PageId page, String regionId, int viewport, int content) {
        Objects.requireNonNull(page, "page"); Objects.requireNonNull(regionId, "regionId");
        ScrollState old = states.get(key(page, regionId));
        int max = Math.max(0, content - viewport); int offset = old == null ? 0 : Math.min(old.offset(), max);
        ScrollState next = new ScrollState(page, regionId, offset, max, viewport, content);
        states.put(key(page, regionId), next); return next;
    }
    public ScrollState scrollBy(PageId page, String regionId, int delta) {
        ScrollState s = states.get(key(page, regionId));
        if (s == null) { s = new ScrollState(page, regionId, 0, 0, 0, 0); states.put(key(page, regionId), s); }
        long target = (long) s.offset() + delta;
        return scrollTo(page, regionId, target < Integer.MIN_VALUE ? Integer.MIN_VALUE : target > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) target);
    }
    public ScrollState scrollTo(PageId page, String regionId, int offset) {
        Objects.requireNonNull(page, "page"); Objects.requireNonNull(regionId, "regionId");
        ScrollState s = states.get(key(page, regionId));
        if (s == null) { s = new ScrollState(page, regionId, 0, 0, 0, 0); }
        int clamped = Math.max(0, Math.min(offset, s.maxOffset()));
        ScrollState next = new ScrollState(page, regionId, clamped, s.maxOffset(), s.viewport(), s.content());
        states.put(key(page, regionId), next); return next;
    }
    public void restore(ScrollState state) {
        Objects.requireNonNull(state, "state"); states.put(key(state.page(), state.regionId()), state);
    }
    public Optional<ScrollState> find(PageId page, String regionId) { return Optional.ofNullable(states.get(key(page, regionId))); }
    public List<ScrollState> all() {
        List<ScrollState> list = new ArrayList<>(states.values());
        list.sort(Comparator.comparing((ScrollState s) -> s.page().value()).thenComparing(ScrollState::regionId));
        return List.copyOf(list);
    }
    public boolean clearPage(PageId page) { return states.values().removeIf(s -> s.page().equals(page)); }
}
