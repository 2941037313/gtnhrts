package com.gtnhrts.compat;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class Ae2TerminalLocationTest {
    private static final BlockPos3 WIRED = new BlockPos3(2, 66, 4);
    private static final BlockPos3 OTHER = new BlockPos3(-7, 64, 11);

    @Test
    void wiredWindowRemainsWiredAfterThePlayerLooksAway() {
        assertEquals(WIRED, Ae2TerminalLocation.resolve(WIRED, false, null, false));
        assertEquals(WIRED, Ae2TerminalLocation.resolve(WIRED, false, OTHER, true));
    }

    @Test
    void wirelessHotkeyDoesNotOverwriteTheTerminalUnderTheCrosshair() {
        assertEquals(WorldStation.AE2_WIRELESS_POS, Ae2TerminalLocation.resolve(null, true, WIRED, true));
    }

    @Test
    void unsyncedWindowCannotCreateAStorageThatRequiresAnAbsentWirelessTerminal() {
        assertNull(Ae2TerminalLocation.resolve(null, false, null, false));
        assertEquals(WIRED, Ae2TerminalLocation.resolve(null, false, WIRED, false));
        assertEquals(WorldStation.AE2_WIRELESS_POS, Ae2TerminalLocation.resolve(null, false, null, true));
    }
}
