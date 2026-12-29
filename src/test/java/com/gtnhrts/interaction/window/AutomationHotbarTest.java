package com.gtnhrts.interaction.window;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AutomationHotbarTest {
    @Test void useAnUnlockedEmptySlotBeforeDisplacingAnyStack() {
        assertEquals(4, AutomationHotbar.choose(0, i -> i == 4 || i == 8, i -> i == 8));
        assertEquals(1, AutomationHotbar.choose(1, i -> i == 1, i -> false));
    }

    @Test void neverBorrowLockedOrSelectedOccupiedSlot() {
        assertEquals(6, AutomationHotbar.choose(8, i -> false, i -> i == 7));
        assertEquals(-1, AutomationHotbar.choose(2, i -> false, i -> i != 2));
        assertEquals(-1, AutomationHotbar.choose(0, i -> true, i -> true));
    }
}
