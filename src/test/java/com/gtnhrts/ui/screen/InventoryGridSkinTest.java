package com.gtnhrts.ui.screen;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InventoryGridSkinTest {
    private static InventoryLayout grid(int height) {
        var box = new CommanderBounds(0, 0, 80, height);
        return new InventoryLayout(box, box, box, box, 4, 20, 20);
    }

    @Test void exactAndPartialRowsMatchTheVisiblePool() {
        var twoRows = grid(40);
        assertEquals(8, InventoryGrid.visibleSlots(twoRows, 0, 100, 12));
        assertEquals(12, InventoryGrid.visibleSlots(twoRows, 1, 100, 12));
        assertEquals(12, InventoryGrid.visibleSlots(twoRows, 19, 100, 12));
        assertEquals(8, InventoryGrid.visibleSlots(twoRows, 20, 100, 12));
        assertEquals(12, InventoryGrid.visibleSlots(grid(41), 0, 100, 16));
        assertEquals(16, InventoryGrid.visibleSlots(grid(42), 19, 100, 16));
    }

    @Test void noExtraCellsAfterAShortLastRowOrAFilterChange() {
        var view = grid(40);
        assertEquals(0, InventoryGrid.visibleSlots(view, 0, 0, 12));
        assertEquals(3, InventoryGrid.visibleSlots(view, 0, 3, 12));
        assertEquals(6, InventoryGrid.visibleSlots(view, 20, 10, 12));
        assertEquals(10, InventoryGrid.visibleSlots(view, 19, 10, 12));
        assertEquals(0, InventoryGrid.visibleSlots(view, 80, 3, 12));
        assertEquals(4, InventoryGrid.visibleSlots(view, 0, 50, 4));
    }
}
