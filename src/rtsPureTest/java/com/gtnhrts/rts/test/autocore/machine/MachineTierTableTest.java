package com.gtnhrts.rts.test.autocore.machine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.autocore.machine.MachineTierTable;
import org.junit.jupiter.api.Test;

class MachineTierTableTest {

    @Test
    void tierZeroHasNoVoltageRequirement() {
        assertTrue(MachineTierTable.isValid(0));
        assertEquals("NONE", MachineTierTable.name(0));
        assertEquals(0L, MachineTierTable.euPerTick(0));
    }

    @Test
    void tierNamesAndVoltagesMatchTheFrozenTable() {
        String[] names = {"NONE", "LV", "MV", "HV", "EV", "IV", "LuV", "ZPM", "UV", "UHV"};
        long[] voltages = {0L, 32L, 128L, 512L, 2_048L, 8_192L, 32_768L, 131_072L, 524_288L,
            2_097_152L};
        for (int tier = 0; tier <= 9; tier++) {
            assertTrue(MachineTierTable.isValid(tier));
            assertEquals(names[tier], MachineTierTable.name(tier));
            assertEquals(voltages[tier], MachineTierTable.euPerTick(tier));
        }
    }

    @Test
    void tiersOutsideTheRangeAreRejected() {
        assertFalse(MachineTierTable.isValid(-1));
        assertFalse(MachineTierTable.isValid(10));
        assertThrows(IllegalArgumentException.class, () -> MachineTierTable.name(-1));
        assertThrows(IllegalArgumentException.class, () -> MachineTierTable.euPerTick(10));
        assertThrows(IllegalArgumentException.class, () -> MachineTierTable.requireValid(11));
    }
}
