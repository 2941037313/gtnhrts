package com.gtnhrts.rts.ui.commander;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.host.ContainerBounds;
import com.gtnhrts.rts.ui.host.HostViewport;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

final class CommanderLayoutTest {
    private static CommanderPage page(String id, int order) {
        return new CommanderPage() {
            public PageId page() { return new PageId(id); } public String titleKey() { return "rts.ui.commander." + (id.contains(".") ? "home" : id); }
            public int order() { return order; } public void attach(CommanderPageContext c) { }
            public void render(Canvas2D c, PageFrame f) { }
        };
    }
    private static List<CommanderPage> pages(int n) { List<CommanderPage> p = new ArrayList<>(); p.add(page("home", 0)); String[] rest = {"tasks", "recipe", "storage", "build", "settings"}; for (int i = 1; i < n; i++) p.add(page(i <= 5 ? rest[i - 1] : "rts.demo.e" + i, i)); return p; }
    private static void inside(Rect r, double w, double h) { assertTrue(r.x() >= 0 && r.y() >= 0); assertTrue(r.x() + r.w() <= w + 0.0001 && r.y() + r.h() <= h + 0.0001, r.toString()); assertTrue(r.w() >= 0 && r.h() >= 0); }
    @Test
    void breakpointsAndNarrowThreeTabPagingFollowCurrentWithoutDeadOrOverlappingRegions() {
        assertEquals(Breakpoints.Mode.FULL, Breakpoints.mode(1080)); assertEquals(Breakpoints.Mode.COMPACT, Breakpoints.mode(720)); assertEquals(Breakpoints.Mode.COMPACT, Breakpoints.mode(1079)); assertEquals(Breakpoints.Mode.NARROW, Breakpoints.mode(719));
        List<CommanderPage> pages = pages(8);
        for (double[] s : new double[][]{{480, 270}, {640, 360}, {800, 450}, {1280, 720}, {1920, 1080}}) {
            Viewport v = Viewport.of(s[0], s[1], 1, 1); assertFalse(v.fallback(), "unexpected fallback " + s[0]);
            PageId cur = s[0] >= 720 ? new PageId("settings") : pages.get(7).page();
            CommanderLayout.Layout l = CommanderLayout.compute(v, pages, cur, 0, 1.0d);
            inside(l.header(), s[0], s[1]); inside(l.tabStrip(), s[0], s[1]); inside(l.content(), s[0], s[1]); inside(l.commandBar(), s[0], s[1]); inside(l.footer(), s[0], s[1]);
            assertTrue(l.header().y() + l.header().h() <= l.tabStrip().y());
            assertTrue(l.tabStrip().x() + l.tabStrip().w() <= l.content().x());
            assertTrue(l.content().y() + l.content().h() <= l.footer().y());
            assertTrue(l.footer().y() <= l.commandBar().y());
            assertTrue(l.commandBar().y() + l.commandBar().h() <= l.footer().y() + l.footer().h());
            for (int i = 1; i < l.tabs().size(); i++) {
                Rect previous = l.tabs().get(i - 1).bounds();
                assertTrue(previous.y() + previous.h() <= l.tabs().get(i).bounds().y() + .001);
            }
            assertTrue(l.content().h() >= 40.0d, "content must remain usable at " + s[0]);
            assertTrue(l.tabs().stream().anyMatch(t -> t.page().equals(cur)), "active page must always be visible");
            if (l.mode() == Breakpoints.Mode.NARROW) {
                assertTrue(l.tabs().size() >= 1 && l.tabs().size() <= 3); assertEquals(3, l.pagerCount()); assertEquals(2, l.pagerIndex());
                for (CommanderLayout.Tab t : l.tabs()) inside(t.bounds(), s[0], s[1]); assertTrue(l.tabs().get(l.tabs().size() - 1).page().equals(new PageId("rts.demo.e7")));
            } else { assertEquals(8, l.tabs().size()); assertEquals(1, l.pagerCount()); }
        }
    }
    @Test
    void nativeContainerAndVirtualWindowAgreeAtEveryScale() {
        for (int[] screen : new int[][]{{854, 480, 2}, {1280, 720, 3}, {1920, 1080, 4}, {2560, 1440, 2}, {3840, 2160, 6}}) {
            int scale = screen[2], width = (screen[0] + scale - 1) / scale, height = (screen[1] + scale - 1) / scale;
            var viewport = Viewport.of(screen[0], screen[1], scale, HostViewport.commanderDpr(screen[0], screen[1], scale));
            var dock = ContainerBounds.fit(viewport, width, height, true);
            assertEquals(width, 2 * dock.left() + dock.width());
            assertEquals(height, 2 * dock.top() + dock.height());
            assertEquals(24, dock.top());
            assertTrue(dock.left() >= 44);
            var layout = CommanderLayout.compute(viewport, pages(6), new PageId("home"), 0, 1, false, dock.window());
            assertEquals(dock.window().x(), layout.window().x());
            assertEquals(dock.window().h(), layout.window().h(), .001);
            assertEquals(dock.width(), layout.window().w() * width / viewport.uiWidth(), .001);
            assertTrue(layout.content().w() > 480);
            assertTrue(ContainerBounds.fit(viewport, width, height, false).width() >= dock.width());
        }
    }
    @Test
    void pagerClampsBoundariesAndFontScaleDoesNotBreakSmallLayout() {
        assertEquals(0, NarrowWindowPager.clamp(-5, 8)); assertEquals(2, NarrowWindowPager.clamp(99, 8)); assertEquals(2, NarrowWindowPager.pageOfIndex(8)); assertEquals(1, NarrowWindowPager.next(0, 8) - 1 + 1); assertEquals(0, NarrowWindowPager.previous(0, 8));
        CommanderLayout.Layout l = CommanderLayout.compute(Viewport.of(480, 270, 1, 1), pages(8), new PageId("rts.demo.e7"), 99, 1.5d); assertEquals(2, l.pagerIndex()); assertTrue(l.tabs().stream().noneMatch(t -> t.page().value().equals("home")));
        assertNotNull(CommanderTabStrip.ellipsize("rts.ui.commander.storage", CommanderShellTest.TEXT, 1.0d, 30));
    }
}
