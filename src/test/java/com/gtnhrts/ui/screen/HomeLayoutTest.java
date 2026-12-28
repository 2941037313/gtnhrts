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
    void normalWindowShowsQueueHistoryAndTwoCompactPatternRowsTogether() {
        var body = new CommanderBounds(55, 46, 555, 484);
        var layout = HomeLayout.fit(body, false);
        int columns = VirtualGrid.columns(body.inset(HomeLayout.PAD), HomeLayout.quickPitch());
        assertTrue(columns >= 14);
        var cards = layout.arrange(1, true, true, 8, (21 + columns - 1) / columns);
        assertEquals(body.w(), cards.queue().w());
        assertTrue(cards.queue().h() >= HomeLayout.FRAME + HomeLayout.ACTIVE_ORDER + HomeLayout.PROGRESS
                + HomeLayout.STATUS + HomeLayout.pendingPitch());
        assertTrue(cards.history().y() > cards.queue().bottom());
        assertTrue(cards.history().h() >= HomeLayout.FRAME + 3 * HomeLayout.recentPitch());
        assertTrue(cards.shortcuts().y() > cards.history().bottom());
        assertEquals(HomeLayout.FRAME + 2 * HomeLayout.quickPitch(), cards.shortcuts().h());
        assertEquals(body.bottom(), cards.shortcuts().bottom());
    }

    @Test
    void recentCraftsUseSingleLineCellsAndKeepTheScrollbarClear() {
        for (int width : new int[]{224, 362, 555, 800}) {
            var area = new CommanderBounds(0, 0, width, 160);
            int cell = HomeLayout.recentCellWidth(area);
            int columns = VirtualGrid.columns(area, cell);
            assertEquals(width < 380 ? 1 : width == 555 ? 2 : 4, columns);
            int slack = width - columns * cell - InventoryLayout.SCROLLBAR;
            assertTrue(slack >= 0 && slack < columns);
        }
        assertTrue(HomeLayout.recentPitch() < HomeLayout.historyPitch(300));
    }

    @Test
    void wideScreenSharesColumnsAndKeepsTheFullHistoryTab() {
        var body = new CommanderBounds(14, 52, 926, 410);
        var layout = HomeLayout.fit(body, false);
        var cards = layout.arrange(23, true, true, 25, 9);
        assertEquals(body.w(), layout.content().w());
        assertEquals(body.bottom(), layout.content().bottom());
        assertTrue(cards.queue().w() > cards.history().w());
        assertTrue(cards.queue().right() < cards.history().x());
        assertEquals(cards.queue().y(), cards.history().y());
        assertEquals(cards.queue().bottom(), cards.history().bottom());
        assertEquals(body.w(), cards.shortcuts().w());
        assertTrue(cards.shortcuts().h() >= HomeLayout.FRAME + HomeLayout.quickPitch());
        assertEquals(body.bottom(), cards.shortcuts().bottom());
    }

    @Test
    void shortWindowsKeepOrderControlsBeforeSuppressingLowerSections() {
        var body = new CommanderBounds(55, 46, 420, 248);
        var layout = HomeLayout.fit(body, true);
        var cards = layout.arrange(1, true, true, 0, 7);
        assertEquals(layout.content(), cards.queue());
        assertEquals(0, cards.history().h());
        assertEquals(0, cards.shortcuts().h());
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
    void panelsStayInsideContentAcrossSmallAndWideWindows() {
        for (int w = 260; w <= 1120; w += 24) {
            for (int h = 190; h <= 680; h += 12) {
                for (boolean interrupted : new boolean[]{true,false}) {
                    var body = new CommanderBounds(14,52,w,h);
                    var layout = HomeLayout.fit(body, interrupted);
                    assertEquals(body.y(), layout.recovery().y());
                    assertEquals(body.y() + (interrupted ? 36 : 0), layout.tabs().y());
                    assertEquals(layout.tabs().y() + 34, layout.content().y());
                    for (int rows : new int[]{0, 1, 60}) {
                        var cards = layout.arrange(4, true, true, 4, rows);
                        var q = cards.queue();
                        var history = cards.history();
                        var grid = cards.shortcuts();
                        assertTrue(history.h() == 0 || q.right() <= history.x() || q.bottom() <= history.y());
                        assertTrue(grid.h() == 0 || Math.max(q.bottom(), history.bottom()) <= grid.y());
                        assertEquals(body.bottom(), grid.h() == 0 ? Math.max(q.bottom(), history.bottom()) : grid.bottom());
                        assertEquals(body.right(), history.right());
                        assertEquals(body.x(), q.x());
                        assertEquals(layout.content().y(), q.y());
                    }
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
