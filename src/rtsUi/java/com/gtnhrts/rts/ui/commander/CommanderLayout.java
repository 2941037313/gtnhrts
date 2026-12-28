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
            int pagerIndex, int pagerCount, Breakpoints.Mode mode, double fontScale) {
        Rect window() { return new Rect(header.x(), header.y(), header.w(), footer.y() + footer.h() - header.y()); }
        Rect arrow(boolean down) {
            Rect r = tabStrip;
            return new Rect(r.x(), down ? r.y() + r.h() - 22 : r.y(), r.w(), 22);
        }
    }
    private CommanderLayout() { }
    public static Layout compute(Viewport viewport, List<CommanderPage> pages, PageId current, int requestedPager, double fontScale) {
        return compute(viewport, pages, current, requestedPager, fontScale, false);
    }
    static Layout compute(Viewport viewport, List<CommanderPage> pages, PageId current, int requestedPager, double fontScale, boolean expanded) {
        return compute(viewport, pages, current, requestedPager, fontScale, expanded, null);
    }
    static Layout compute(Viewport viewport, List<CommanderPage> pages, PageId current, int requestedPager,
            double fontScale, boolean expanded, Rect window) {
        Objects.requireNonNull(viewport); Objects.requireNonNull(pages);
        double w = Breakpoints.clampWidth(viewport.uiWidth()), h = Breakpoints.clampHeight(viewport.uiHeight());
        double scale = Double.isFinite(fontScale) && fontScale > 0.0d ? Math.min(2.0d, Math.max(0.75d, fontScale)) : 1.0d;
        // 0.2.0.5 CommanderFrame: symmetric window, equal top/bottom strips and a vertical tool shelf.
        double margin = h < 340 ? 8 : 16;
        double width = window == null ? Math.min(1180, w - 2 * margin) : window.w();
        double height = window == null ? h - 2 * margin : window.h();
        double x = window == null ? Math.floor((w - width) / 2) : window.x();
        if (window != null) margin = window.y();
        double bar = height < 340 ? 28 : height < 510 ? 36 : height < 650 ? 42 : 46;
        double rail = expanded ? Math.min(132, width / 4) : width >= 740 ? 54 : width >= 470 ? 44 : 34;
        Rect header = new Rect(x, margin, width, bar);
        Rect footer = new Rect(x, margin + height - bar, width, bar);
        Rect strip = new Rect(x, margin + bar, rail, height - 2 * bar);
        Rect content = new Rect(x + rail, strip.y(), width - rail - 10, strip.h());
        double commandW = Math.min(330, width * .41);
        Rect command = new Rect(x + width - commandW - 10, footer.y() + 5, commandW, bar - 10);
        boolean shelf = pages.stream().anyMatch(p -> p.page().equals(ToolsPage.ID));
        boolean paged = !shelf && Breakpoints.mode(w) == Breakpoints.Mode.NARROW;
        int pager = paged ? NarrowWindowPager.followCurrent(requestedPager, pages, current, true) : 0;
        List<CommanderPage> visible = paged ? NarrowWindowPager.visiblePage(pages, pager) : pages;
        List<PageId> destinations = new ArrayList<>();
        if (shelf) {
            for (String id : List.of("home", "rts.ui.inventory", "rts.recipe.patterns", "rts.recipe.tree", "storage", ToolsPage.ID.value())) {
                destinations.add(new PageId(id));
            }
        }
        for (var p : visible) {
            if (!destinations.contains(p.page()) && !(shelf && p.page().value().equals("settings"))) destinations.add(p.page());
        }
        double inset = rail >= 50 ? 7 : 3, arrow = paged ? 22 : 0;
        double pitch = Math.min(44, (strip.h() - 2 * arrow) / Math.max(1, destinations.size()));
        List<Tab> tabs = new ArrayList<>();
        for (int i = 0; i < destinations.size(); i++) {
            PageId id = destinations.get(i);
            var page = visible.stream().filter(p -> p.page().equals(id)).findFirst().orElse(null);
            String label = page == null ? "rts.ui.commander." + id.value().substring(id.value().lastIndexOf('.') + 1) : page.titleKey();
            tabs.add(new Tab(page == null ? -1 : pages.indexOf(page), id, label,
                    new Rect(x + inset, strip.y() + arrow + pitch * i, rail - 2 * inset, pitch)));
        }
        return new Layout(header, strip, content, command, footer, List.copyOf(tabs), pager,
                paged ? NarrowWindowPager.pageCount(pages.size()) : 1, Breakpoints.mode(w), scale);
    }
}
