package com.gtnhrts.compat;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class Ae2TerminalLocationTest {
    private static final BlockPos3 WIRED = new BlockPos3(2, 66, 4);

    @Test
    void wiredWindowRemainsWiredAfterThePlayerLooksAway() {
        assertEquals(WIRED, Ae2TerminalLocation.resolve(WIRED, null, null));
        assertEquals(WIRED, Ae2TerminalLocation.resolve(WIRED, null, Ae2TerminalLocation.link("a")));
    }

    @Test
    void wirelessInventoryRequiresMatchingActualAndSelectedLink() {
        Object first = Ae2TerminalLocation.link("network-one");
        Object second = Ae2TerminalLocation.link("network-two");
        assertEquals(WorldStation.AE2_WIRELESS_POS, Ae2TerminalLocation.resolve(null, first,
                Ae2TerminalLocation.link("network-one")));
        assertNull(Ae2TerminalLocation.resolve(null, first, second));
        assertNull(Ae2TerminalLocation.resolve(null, first, null));
        assertNull(Ae2TerminalLocation.resolve(null, null, first));
        assertFalse(first.toString().contains("network-one"));
        assertEquals(first.toString(), second.toString());
    }

    @Test
    void unsyncedWindowCannotCreateAStorageThatRequiresAnAbsentWirelessTerminal() {
        assertNull(Ae2TerminalLocation.resolve(null, null, null));
        assertNull(Ae2TerminalLocation.link(null));
        assertNull(Ae2TerminalLocation.link(""));
    }
}
