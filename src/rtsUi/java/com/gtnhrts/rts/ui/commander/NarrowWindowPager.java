package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.PageId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Clamps and follows the current tab in narrow mode; at most three tabs per page. */
public final class NarrowWindowPager {
    private NarrowWindowPager() { }
    public static int pageCount(int tabCount) { return Math.max(1, (Math.max(0, tabCount) + Breakpoints.TABS_PER_NARROW_PAGE - 1) / Breakpoints.TABS_PER_NARROW_PAGE); }
    public static int clamp(int requested, int tabCount) { return Math.max(0, Math.min(requested, pageCount(tabCount) - 1)); }
    public static int pageOfIndex(int tabIndex) { return Math.max(0, tabIndex) / Breakpoints.TABS_PER_NARROW_PAGE; }
    public static int followCurrent(int requested, List<CommanderPage> pages, PageId current, boolean narrow) {
        Objects.requireNonNull(pages); int count = pages.size(); int page = clamp(requested, count); if (!narrow || current == null) return page;
        for (int i = 0; i < count; i++) if (pages.get(i).page().equals(current)) return pageOfIndex(i); return page;
    }
    public static int previous(int page, int tabCount) { return clamp(page - 1, tabCount); }
    public static int next(int page, int tabCount) { return clamp(page + 1, tabCount); }
    public static List<CommanderPage> visiblePage(List<CommanderPage> pages, int page) {
        int count = pages.size(); int index = clamp(page, count); int from = index * Breakpoints.TABS_PER_NARROW_PAGE; int to = Math.min(count, from + Breakpoints.TABS_PER_NARROW_PAGE); return List.copyOf(pages.subList(from, to));
    }
}
