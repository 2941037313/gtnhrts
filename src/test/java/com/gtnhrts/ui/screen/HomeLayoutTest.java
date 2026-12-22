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
    void referenceWidthShowsFourPatternTilesAndThreeOrMoreMachines() {
        var layout = HomeLayout.of(816, 410);
        assertFalse(layout.tabbed());
        assertEquals(2, layout.patternColumns());
        assertEquals(2, layout.patternRows());
        assertTrue(layout.machineRows() >= 3);
        assertTrue(layout.queueWidth() > layout.sideWidth());
    }

    @Test
    void panelsStayInsideContentAcrossSmallAndWideWindows() {
        for (int w = 220; w <= 1120; w += 16) {
            for (int h = 120; h <= 680; h += 8) {
                var layout = HomeLayout.of(w, h);
                if (layout.tabbed()) {
                    assertEquals(w, layout.sideWidth());
                    assertEquals(w, layout.queueWidth());
                    assertEquals(h - (layout.inlineHeader() ? 32 : 68), layout.patternHeight());
                    assertTrue(layout.bodyHeight() >= 88);
                } else {
                    assertEquals(w, layout.queueWidth() + HomeLayout.GAP + layout.sideWidth());
                    assertEquals(h - 38, layout.patternHeight() + HomeLayout.GAP + layout.machineHeight());
                }
                assertTrue(layout.machineRows() * 44 + 36 <= layout.machineHeight());
                assertTrue(layout.patternRows() * 40 + 36 <= layout.patternHeight());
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
        assertTrue(detail.contains("4125 mB"));
    }
}
