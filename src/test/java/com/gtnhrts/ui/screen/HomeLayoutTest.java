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
        var layout = HomeLayout.fit(new CommanderBounds(14, 52, 816, 410), 12, false);
        assertFalse(layout.tabbed());
        assertEquals(408 - 6, layout.queue().w());
        assertEquals(layout.queue().w(), layout.machines().w());
        assertEquals(6, layout.shortcutCount(80));
        assertEquals(2, layout.shortcutCount(2));
        assertEquals(816, layout.shortcuts().w());
    }

    @Test
    void panelsStayInsideContentAcrossSmallAndWideWindows() {
        for (int w = 260; w <= 1120; w += 16) {
            for (int h = 190; h <= 680; h += 8) {
                for (boolean interrupted : new boolean[]{true,false}) {
                    var body = new CommanderBounds(14,52,w,h);
                    var layout = HomeLayout.fit(body, 10, interrupted);
                    if (layout.tabbed()) {
                        assertEquals(body.w(), layout.queue().w());
                        assertEquals(layout.machines(), layout.queue());
                    } else {
                        assertEquals(layout.queue().right() + 10, layout.machines().x());
                    }
                    assertEquals(body.right(), layout.machines().right());
                    assertTrue(layout.queue().h() >= 120);
                    assertTrue(layout.tabs().bottom() <= layout.recovery().y());
                    assertTrue(layout.recovery().bottom() <= layout.queue().y());
                    assertTrue(layout.queue().bottom() <= layout.shortcuts().y());
                    assertEquals(body.bottom(), layout.shortcuts().bottom());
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
