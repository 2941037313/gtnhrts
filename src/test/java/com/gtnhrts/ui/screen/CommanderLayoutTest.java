package com.gtnhrts.ui.screen;

import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CommanderLayoutTest {
    @Test
    void navAndFooterStayOutsideTheWorkspaceAtBothDockSizes() {
        int routes = LiquidCommanderScreen.Route.values().length;
        for (int width : new int[]{640, 735, 736, 868, 1140, 1180}) {
            for (int height : new int[]{480, 654, 720}) {
                for (boolean collapsed : new boolean[]{true, false}) {
                    int rail = CommanderLayout.railWidth(width, collapsed);
                    CommanderLayout frame = new CommanderLayout(180, 10, width, height, rail);
                    assertTrue(frame.pageWidth() >= 540);
                    assertTrue(frame.pageHeight() >= 360);
                    assertTrue(frame.pageX() > frame.x() + rail);
                    assertTrue(frame.pageX() + frame.pageWidth() < frame.x() + width);
                    assertTrue(frame.pageY() + frame.pageHeight() < frame.footerY());
                    int step = CommanderLayout.navStep(height, routes);
                    assertTrue(step >= 32);
                    assertTrue(frame.y() + CommanderLayout.HEADER + 17 + routes * step <= frame.footerY());
                    if (collapsed || width < 736) assertEquals(CommanderLayout.COMPACT_RAIL, rail);
                }
            }
        }
    }

    @Test
    void searchResultsAndBlankSpaceBlockUnderlyingButtonsAndScrolling() {
        LiquidWidgets widgets = new LiquidWidgets();
        AtomicInteger taps = new AtomicInteger();
        widgets.beginFrame();
        widgets.addHit(0, 0, 360, 240, () -> taps.addAndGet(10), () -> taps.addAndGet(100));
        widgets.registerScrollRegion("inventory", 0, 0, 360, 240, 50, 8);
        widgets.deferTooltip("underneath", 32, 32);
        widgets.beginSearchOverlay(24, 24, 240, 180, 32, 32);
        widgets.addHit(32, 32, 200, 32, taps::incrementAndGet);
        assertNull(widgets.getDeferredTooltipText());
        assertTrue(widgets.handleMouseClicked(44, 44, 0));
        assertTrue(widgets.handleMouseClicked(44, 44, 1));
        assertTrue(widgets.handleMouseClicked(26, 132, 0));
        assertTrue(widgets.handleMouseWheel(44, 44, -120, false));
        assertEquals(0, widgets.getScrollOffset("inventory"));
        assertEquals(1, taps.get());
        assertTrue(widgets.handleMouseClicked(290, 132, 0));
        assertEquals(11, taps.get());
        widgets.beginFrame();
        assertFalse(widgets.isOverSearchOverlay(44, 44));
    }
}
