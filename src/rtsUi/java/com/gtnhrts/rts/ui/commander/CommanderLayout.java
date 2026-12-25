package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Virtual-pixel layout shared with the P106 Viewport; no physical pixels or business recomputation. */
public final class CommanderLayout {
    public record Tab(int pageIndex, PageId page, String titleKey, Rect bounds) { }
    public record Layout(Rect header, Rect tabStrip, Rect content, Rect commandBar, Rect footer, List<Tab> tabs,
            int pagerIndex, int pagerCount, Breakpoints.Mode mode, double fontScale) { }
    private CommanderLayout() { }
    public static Layout compute(Viewport viewport, List<CommanderPage> pages, PageId current, int requestedPager, double fontScale) {
        Objects.requireNonNull(viewport); Objects.requireNonNull(pages);
        double w = Breakpoints.clampWidth(viewport.uiWidth()), h = Breakpoints.clampHeight(viewport.uiHeight());
        double scale = Double.isFinite(fontScale) && fontScale > 0.0d ? Math.min(2.0d, Math.max(0.75d, fontScale)) : 1.0d;
        Breakpoints.Mode mode = Breakpoints.mode(w); double margin = 8.0d, headerH = 30.0d * scale, tabH = 24.0d, commandH = 26.0d, footerH = 16.0d, gap = 4.0d;
        double innerW = Math.max(0.0d, w - margin * 2.0d);
        double headerY = margin; double tabY = headerY + headerH + gap; double contentY = tabY + tabH + gap;
        double footerY = h - margin - footerH; double commandY = footerY - gap - commandH; double contentH = Math.max(0.0d, commandY - gap - contentY);
        Rect header = new Rect(margin, headerY, innerW, headerH), tabStrip = new Rect(margin, tabY, innerW, tabH);
        Rect content = new Rect(margin, contentY, innerW, contentH), commandBar = new Rect(margin, commandY, innerW, commandH), footer = new Rect(margin, footerY, innerW, footerH);
        boolean narrow = mode == Breakpoints.Mode.NARROW; int count = pages.size(); int pager = narrow ? NarrowWindowPager.followCurrent(requestedPager, pages, current, true) : 0;
        List<CommanderPage> visible = narrow ? NarrowWindowPager.visiblePage(pages, pager) : List.copyOf(pages);
        List<Tab> tabs = new ArrayList<>(); int n = visible.size(); double tabGap = 4.0d; double arrowW = narrow ? 22.0d : 0.0d; double tabStart = margin + (narrow ? arrowW + tabGap : 0.0d);
        double tabAreaW = Math.max(0.0d, innerW - (narrow ? 2.0d * (arrowW + tabGap) : 0.0d)); double tabW = n == 0 ? 0.0d : Math.max(0.0d, (tabAreaW - tabGap * (n - 1)) / n);
        for (int i = 0; i < n; i++) { CommanderPage page = visible.get(i); int index = narrow ? pager * Breakpoints.TABS_PER_NARROW_PAGE + i : i; tabs.add(new Tab(index, page.page(), page.titleKey(), new Rect(tabStart + i * (tabW + tabGap), tabY, tabW, tabH))); }
        return new Layout(header, tabStrip, content, commandBar, footer, List.copyOf(tabs), pager, narrow ? NarrowWindowPager.pageCount(count) : 1, mode, scale);
    }
}
