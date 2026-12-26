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
    void referenceWidthUsesEqualCardsAndAtMostSixRecipes() {
        var layout = HomeLayout.fit(new CommanderBounds(14, 52, 816, 410), false, 80);
        assertFalse(layout.tabbed());
        assertEquals(408 - 4, layout.queue().w());
        assertEquals(52, layout.shortcuts().h());
        assertEquals(layout.queue().w(), layout.machines().w());
        assertEquals(6, layout.shortcutCount(80));
        assertEquals(2, layout.shortcutCount(2));
        assertEquals(816, layout.shortcuts().w());
    }

    @Test
    void emptyShortcutBarAndSingleRowLeaveSpaceForTheOrders() {
        for (int width : new int[]{550, 830, 1086, 1164}) {
            var body = new CommanderBounds(0, 0, width, 604);
            assertEquals(36, HomeLayout.fit(body, false, 0).shortcuts().h());
            for (int count = 1; count <= 6; count++) {
                var layout = HomeLayout.fit(body, false, count);
                assertEquals(count, layout.shortcutCount(count));
                assertEquals(52, layout.shortcuts().h());
                assertTrue(layout.queue().h() >= 500);
            }
        }
        assertTrue(FAULT.fault());
        assertTrue(BLOCKED.fault());
        assertFalse(UNKNOWN.fault());
        assertFalse(FAULT.busy());
        assertTrue(FAULT.compareTo(PROCESSING) < 0);
    }

    @Test
    void framesStopAtTheLastRowWithoutMovingRecipeShortcuts() {
        for (int width : new int[]{550, 830, 1086}) {
            var layout = HomeLayout.fit(new CommanderBounds(8, 44, width, 604), false, 3);
            var shelf = layout.shortcuts();
            var one = layout.queueCard(1, false, false);
            assertEquals(52 + UiDensity.current().order, one.h());
            assertEquals(84, layout.machineCard(0).h());
            assertEquals(UiDensity.current().order, layout.queueCard(2, false, false).h() - one.h());
            assertEquals(UiDensity.current().line, layout.machineCard(2).h() - layout.machineCard(1).h());
            assertTrue(layout.queueCard(0, false, false).h() < 200);
            assertEquals(37, layout.queueCard(1, true, true).h() - layout.queueCard(1, true, false).h());
            assertEquals(layout.queue(), layout.queueCard(100, true, true));
            assertEquals(layout.machines(), layout.machineCard(100));
            assertEquals(44, shelf.y());
            assertEquals(shelf.bottom() + CommanderBounds.GAP + (layout.tabbed() ? 34 : 0), one.y());
            assertEquals(one.y(), layout.machineCard(100).y());
            assertEquals(one.y(), layout.queueCard(100, true, true).y());
        }
    }

    @Test
    void panelsStayInsideContentAcrossSmallAndWideWindows() {
        for (int w = 260; w <= 1120; w += 16) {
            for (int h = 190; h <= 680; h += 8) {
                for (boolean interrupted : new boolean[]{true,false}) {
                    var body = new CommanderBounds(14,52,w,h);
                    var layout = HomeLayout.fit(body, interrupted, 4);
                    if (layout.tabbed()) {
                        assertEquals(body.w(), layout.queue().w());
                        assertEquals(layout.machines(), layout.queue());
                    } else {
                        assertEquals(layout.queue().right() + 8, layout.machines().x());
                    }
                    assertEquals(body.right(), layout.machines().right());
                    assertTrue(layout.queue().h() >= 120);
                    assertEquals(body.y(), layout.recovery().y());
                    assertTrue(layout.recovery().bottom() <= layout.shortcuts().y());
                    assertTrue(layout.shortcuts().bottom() <= layout.tabs().y());
                    assertTrue(layout.tabs().bottom() <= layout.queue().y());
                    assertEquals(body.bottom(), layout.queue().bottom());
                    if (layout.shortcuts().h() == 0) assertEquals(0, layout.shortcutCount(10));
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
