package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.ui.PageId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Pure per-page model store; callers receive copies and defaults for unopened pages. */
public final class PageStateStore {
    private final Map<PageId, PageState> states = new LinkedHashMap<>();
    public PageState state(PageId page) { Objects.requireNonNull(page); PageState s = states.get(page); return s == null ? PageState.defaults(page) : s; }
    public void restore(PageState state) { Objects.requireNonNull(state); states.put(state.page(), state); }
    public void setTab(PageId page, String tab) { PageState s = state(page); states.put(page, new PageState(page, tab, s.filters(), s.collapsed(), s.focusedTargetId())); }
    public void setFilter(PageId page, String key, String value) {
        Objects.requireNonNull(value); PageState s = state(page); Map<String,String> f = new LinkedHashMap<>(s.filters()); f.put(key, value);
        states.put(page, new PageState(page, s.activeTab(), f, s.collapsed(), s.focusedTargetId()));
    }
    public void removeFilter(PageId page, String key) { PageState s = state(page); Map<String,String> f = new LinkedHashMap<>(s.filters()); f.remove(key); states.put(page, new PageState(page,s.activeTab(),f,s.collapsed(),s.focusedTargetId())); }
    public void toggleCollapsed(PageId page, String section) {
        Objects.requireNonNull(section); PageState s = state(page); java.util.Set<String> c = new java.util.LinkedHashSet<>(s.collapsed());
        if (!c.remove(section)) c.add(section); states.put(page, new PageState(page,s.activeTab(),s.filters(),c,s.focusedTargetId()));
    }
    public void setFocused(PageId page, String targetId) { PageState s = state(page); states.put(page, new PageState(page,s.activeTab(),s.filters(),s.collapsed(), targetId)); }
    public List<PageState> all() {
        List<PageState> list = new ArrayList<>(states.values()); list.sort(Comparator.comparing(s -> s.page().value())); return List.copyOf(list);
    }
}
