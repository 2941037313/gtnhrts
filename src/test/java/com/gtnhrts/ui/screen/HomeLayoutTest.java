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
    void queueKeepsTheLeftColumnWhenSwitchingToDetailedHistory() {
        for (int width : new int[]{555, 742, 846, 1076, 1180}) {
            var body = new CommanderBounds(55, 46, width, 576);
            var layout = HomeLayout.fit(body, false);
            assertEquals(body.x(), layout.queue().x());
            assertEquals(body.h(), layout.queue().h());
            assertEquals((width - 6) * 0.70, layout.queue().w(), 0.99);
            assertEquals((width - 6) * 0.30, layout.side().w(), 0.99);
            assertEquals(6, layout.side().x() - layout.queue().right());
            assertEquals(body.right(), layout.side().right());
            assertEquals(body.bottom(), layout.side().bottom());
            assertEquals(layout.side().x() + HomeLayout.PAD, layout.tabs().x());
            var cards = layout.arrange(2, 3);
            assertEquals(layout.side().x(), cards.recent().x());
            assertEquals(body.y(), cards.recent().y());
            assertEquals(cards.recent().w(), cards.shortcuts().w());
            assertEquals(cards.recent().x(), cards.shortcuts().x());
            assertEquals(HomeLayout.RECENT_FRAME + 2 * HomeLayout.recentPitch(), cards.recent().h());
            assertEquals(6, cards.shortcuts().y() - cards.recent().bottom());
            assertEquals(HomeLayout.FRAME + 3 * HomeLayout.quickPitch(), cards.shortcuts().h());
        }
    }

    @Test
    void fullscreenQueueUsesSeventyPercentWithAndWithoutNei() {
        // At 1920 × 1080 the expanded Chinese navigation and right margin use 104 logical pixels.
        var withNei = HomeLayout.fit(new CommanderBounds(96, 46, 742, 564), false);
        var withoutNei = HomeLayout.fit(new CommanderBounds(96, 46, 1076, 564), false);
        assertEquals(515, withNei.queue().w());
        assertEquals(221, withNei.side().w());
        assertEquals(749, withoutNei.queue().w());
        assertEquals(321, withoutNei.side().w());
        int pitch = UiDensity.COMFORTABLE.slot + 2;
        assertEquals(5, VirtualGrid.columns(withNei.side().inset(HomeLayout.PAD), pitch));
        assertEquals(8, VirtualGrid.columns(withoutNei.side().inset(HomeLayout.PAD), pitch));
    }

    @Test
    void recentItemsPackByActualWidthAndWrapBeforeTheNextItem() {
        var widths = List.of(79, 86, 86, 98);
        assertEquals(List.of(widths), HomeLayout.recentLines(widths, 349, n -> n));
        assertEquals(List.of(List.of(79, 86, 86), List.of(98)), HomeLayout.recentLines(widths, 348, n -> n));
        assertEquals(List.of(List.of(79), List.of(600), List.of(86, 98)),
                HomeLayout.recentLines(List.of(79, 600, 86, 98), 480, n -> n));
        assertTrue(HomeLayout.recentLines(List.<Integer>of(), 480, n -> n).isEmpty());
    }

    @Test
    void recentAndQuickOrdersShareSpaceWithoutStretchingShortLists() {
        var body = new CommanderBounds(96, 46, 742, 576);
        var layout = HomeLayout.fit(body, false);
        var shortLists = layout.arrange(1, 2);
        assertEquals(HomeLayout.RECENT_FRAME + HomeLayout.recentPitch(), shortLists.recent().h());
        assertEquals(HomeLayout.FRAME + 2 * HomeLayout.quickPitch(), shortLists.shortcuts().h());
        var full = layout.arrange(32, 30);
        assertTrue(full.recent().h() > shortLists.recent().h());
        assertTrue(full.shortcuts().h() > shortLists.shortcuts().h());
        assertEquals(0, (full.recent().h() - HomeLayout.RECENT_FRAME) % HomeLayout.recentPitch());
        assertEquals(body.bottom(), full.shortcuts().bottom());
        var fewRecent = layout.arrange(1, 30);
        assertTrue(fewRecent.shortcuts().h() > full.shortcuts().h());
        assertEquals(body.bottom(), fewRecent.shortcuts().bottom());
        var fewPatterns = layout.arrange(32, 1);
        assertTrue(fewPatterns.recent().h() > full.recent().h());
        assertEquals(HomeLayout.FRAME + HomeLayout.quickPitch(), fewPatterns.shortcuts().h());
        assertEquals(body.bottom(), fewPatterns.shortcuts().bottom());
    }

    @Test
    void emptyListsReserveOnlyTheHistorySelector() {
        var layout = HomeLayout.fit(new CommanderBounds(14, 52, 1060, 670), false);
        var noRecent = layout.arrange(0, 100);
        assertEquals(HomeLayout.RECENT_FRAME, noRecent.recent().h());
        assertEquals(layout.side().bottom(), noRecent.shortcuts().bottom());
        var noPatterns = layout.arrange(40, 0);
        assertEquals(layout.side(), noPatterns.recent());
        assertEquals(0, noPatterns.shortcuts().h());
        var empty = layout.arrange(0, 0);
        assertEquals(HomeLayout.RECENT_FRAME, empty.recent().h());
        assertEquals(0, empty.shortcuts().h());
    }

    @Test
    void recoveryBannerLeavesBothColumnsAndTheTwoRightListsVisible() {
        var body = new CommanderBounds(55, 46, 555, 248);
        var layout = HomeLayout.fit(body, true);
        var cards = layout.arrange(32, 80);
        assertEquals(body.y(), layout.recovery().y());
        assertEquals(layout.recovery().bottom() + 4, layout.queue().y());
        assertEquals(layout.queue().y(), cards.recent().y());
        assertTrue(layout.queue().h() >= HomeLayout.FRAME + HomeLayout.ACTIVE_ORDER + HomeLayout.PROGRESS
                + HomeLayout.STATUS + 3 + HomeLayout.pendingPitch());
        assertTrue(cards.recent().h() >= HomeLayout.RECENT_FRAME + HomeLayout.recentPitch());
        assertTrue(cards.shortcuts().h() >= HomeLayout.FRAME + HomeLayout.quickPitch());
        assertEquals(body.bottom(), cards.shortcuts().bottom());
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
                    assertEquals(body.y() + (interrupted ? 36 : 0), layout.queue().y());
                    assertEquals(layout.queue().y(), layout.side().y());
                    assertEquals(layout.queue().bottom(), layout.side().bottom());
                    for (int rows : new int[]{0, 1, 60}) {
                        var cards = layout.arrange(4, rows);
                        assertTrue(layout.queue().right() < cards.recent().x());
                        assertTrue(cards.recent().bottom() <= cards.shortcuts().y());
                        assertTrue(cards.shortcuts().bottom() <= body.bottom());
                        assertEquals(body.right(), cards.recent().right());
                        assertEquals(body.right(), cards.shortcuts().right());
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
