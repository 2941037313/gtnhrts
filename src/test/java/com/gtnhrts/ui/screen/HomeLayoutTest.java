package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.ui.screen.HomeStatus.Machine.*;
import static org.junit.jupiter.api.Assertions.*;

class HomeLayoutTest {
    @Test
    void wideOverviewCombinesQueueWithRepeatOrderHistory() {
        var body = new CommanderBounds(14, 52, 816, 410);
        var layout = HomeLayout.fit(body, false);
        assertFalse(layout.tabbed());
        assertEquals((816 - 8) * 55 / 100, layout.queue().w());
        assertTrue(layout.queue().w() > layout.history().w());
        assertEquals(body.y() + 34, layout.queue().y());
        assertEquals(layout.queue().y(), layout.history().y());
        assertEquals(body.bottom(), layout.history().bottom());
        assertEquals(body.w(), layout.historyCard(10, true).w());
    }

    @Test
    void quickOrdersUseSpareRoomKeepingAnActiveAndAPendingOrderVisible() {
        var body = new CommanderBounds(55, 46, 764, 500);
        var layout = HomeLayout.fit(body, false);
        int height = layout.cardHeight(23, true, true, 23, 8);
        assertTrue(height >= layout.queueCard(1, true, true).h());
        var shortcuts = layout.shortcuts(height, 8);
        assertEquals(body.w(), shortcuts.w());
        assertEquals(body.bottom(), shortcuts.bottom());
        assertTrue(shortcuts.h() >= HomeLayout.QUICK_ROW);
        assertEquals(0, layout.shortcuts(height, 0).h());
        assertEquals(layout.queue().h(), layout.cardHeight(23, true, true, 23, 0));
        var small = HomeLayout.fit(body.top(240), true);
        assertEquals(0, small.shortcuts(small.cardHeight(1, true, true, 0, 7), 7).h());
    }

    @Test
    void evenShortListsAndQuickOrderGridsUseAllSpaceAboveTheFooter() {
        for (int w : new int[]{410, 840, 1180}) for (int h : new int[]{212, 350, 625, 820}) {
            var frame = CommanderFrame.fit(new CommanderBounds(17, 21, w, h), false);
            var layout = HomeLayout.fit(frame.body(), false);
            assertEquals(frame.footer().y(), layout.historyCard(1, true).bottom());
            for (int rows : new int[]{0, 1, 3, 60}) {
                int top = layout.cardHeight(4, false, false, 4, rows);
                var quick = layout.shortcuts(top, rows);
                int end = quick.h() == 0 ? layout.queue().top(top).bottom() : quick.bottom();
                assertEquals(frame.footer().y(), end);
                if (quick.h() > 0) assertEquals(layout.queue().y() + top + CommanderBounds.GAP, quick.y());
            }
        }
    }

    @Test
    void faultsSortBeforeRunningMachines() {
        assertTrue(FAULT.fault());
        assertTrue(BLOCKED.fault());
        assertFalse(UNKNOWN.fault());
        assertFalse(FAULT.busy());
        assertTrue(FAULT.compareTo(PROCESSING) < 0);
    }

    @Test
    void framesStopAtTheLastRowButKeepTheirStartingPosition() {
        for (int width : new int[]{550, 830, 1086}) {
            var layout = HomeLayout.fit(new CommanderBounds(8, 44, width, 604), false);
            var one = layout.queueCard(1, false, false);
            assertEquals(52 + UiDensity.current().order, one.h());
            assertEquals(184, layout.historyCard(0, false).h());
            assertEquals(UiDensity.current().order, layout.queueCard(2, false, false).h() - one.h());
            assertEquals(UiDensity.current().order, layout.historyCard(2, false).h() - layout.historyCard(1, false).h());
            assertTrue(layout.queueCard(0, false, false).h() < 200);
            assertEquals(37, layout.queueCard(1, true, true).h() - layout.queueCard(1, true, false).h());
            assertEquals(layout.queue(), layout.queueCard(100, true, true));
            assertEquals(layout.history(), layout.historyCard(100, false));
            assertEquals(44 + 34, one.y());
            assertEquals(one.y(), layout.historyCard(100, false).y());
            assertEquals(one.y(), layout.queueCard(100, true, true).y());
        }
    }

    @Test
    void panelsStayInsideContentAcrossSmallAndWideWindows() {
        for (int w = 260; w <= 1120; w += 16) {
            for (int h = 190; h <= 680; h += 8) {
                for (boolean interrupted : new boolean[]{true,false}) {
                    var body = new CommanderBounds(14,52,w,h);
                    var layout = HomeLayout.fit(body, interrupted);
                    if (layout.tabbed()) {
                        assertEquals(body.w(), layout.queue().w());
                        assertEquals(layout.history(), layout.queue());
                    } else {
                        assertEquals(layout.queue().right() + 8, layout.history().x());
                    }
                    assertEquals(body.right(), layout.history().right());
                    assertTrue(layout.queue().h() >= 120);
                    assertEquals(body.y(), layout.recovery().y());
                    assertEquals(body.y() + (interrupted ? 36 : 0), layout.tabs().y());
                    assertEquals(layout.tabs().y() + 34, layout.queue().y());
                    assertTrue(layout.tabs().bottom() <= layout.queue().y());
                    assertEquals(body.bottom(), layout.queue().bottom());
                }
            }
        }
    }

    @Test
    void unreachableAndAssignedStationsAreNeverReportedIdle() {
        assertEquals(UNKNOWN, HomeStatus.machine(null, false, false, false, false, true));
        assertEquals(EXCLUDED, HomeStatus.machine(false, false, false, false, false, false));
        assertEquals(IDLE, HomeStatus.machine(false, false, false, false, false, true));
        assertEquals(PROCESSING, HomeStatus.machine(true, false, false, false, false, true));
        assertEquals(CHECK_OUTPUT, HomeStatus.machine(false, true, false, false, true, true));
        assertEquals(RESERVED, HomeStatus.machine(null, true, false, false, true, true));
        assertEquals(LOADING, HomeStatus.machine(false, true, true, false, true, true));
        // One machine can be processing while the same order still has inputs for the other.
        assertEquals(PROCESSING, HomeStatus.machine(true, true, true, false, false, true));
        assertEquals(BLOCKED, HomeStatus.machine(true, true, true, true, true, true));
        assertTrue(CHECK_OUTPUT.busy());
        assertFalse(UNKNOWN.busy());
    }

    @Test
    void quickOrdersAndShortagesRetainFluidUnits() {
        var fluid = ItemKey.fluid("ethylene", "Ethylene");
        var cell = ItemKey.of("test:cell");
        assertEquals(1, HomeStatus.orderSize(cell));
        assertEquals(1000, HomeStatus.orderSize(fluid));
        var plan = ProductionPlan.fail(cell, 8, Map.of(),
                List.of(new ProductionPlan.MissingRequirement(fluid, 4125, "")), null, "");
        String detail = HomeStatus.detail(plan);
        assertTrue(detail.contains("Ethylene"));
        assertTrue(detail.contains("4125 L"));
    }
}
