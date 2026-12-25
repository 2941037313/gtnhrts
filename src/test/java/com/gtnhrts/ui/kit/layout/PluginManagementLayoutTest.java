package com.gtnhrts.ui.kit.layout;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginManagementLayoutTest {
    @Test
    void backButtonStaysInsidePanelAndClearOfAllInventorySlots() {
        for (int[] gui : new int[][] { {320, 240}, {427, 240}, {640, 360}, {960, 540}, {1920, 1080} }) {
            var layout = PluginManagementLayout.resolve(gui[0], gui[1]);
            var back = layout.back;
            assertTrue(layout.panel.contains(back.x, back.y));
            assertTrue(layout.panel.contains(back.right() - 1, back.bottom() - 1));
            assertTrue(back.y > layout.installed.bottom());
            assertTrue(back.y > layout.inventoryGrid.bottom());
            assertTrue(layout.install.bottom() < layout.inventoryGrid.y);
            assertTrue(layout.installed.right() < layout.inventoryGrid.x);
        }
    }
}
