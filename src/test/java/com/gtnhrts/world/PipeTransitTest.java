package com.gtnhrts.world;

import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PipeTransitTest {
    @Test void aJunctionDoesNotAuthorizeCollectingFromEveryStorage() {
        int connected = ForgeDirection.WEST.flag | ForgeDirection.NORTH.flag;
        assertEquals((int) ForgeDirection.NORTH.flag, PipeTransit.singleExit(connected, ForgeDirection.EAST));
        assertNull(PipeTransit.singleExit(connected | ForgeDirection.UP.flag, ForgeDirection.EAST));
        assertNull(PipeTransit.singleExit(connected, ForgeDirection.NORTH));
    }

    @Test void onlyNewReceiptsRenewTheWaitForInFlightOutput() {
        var transit = new PipeTransit();
        assertFalse(transit.waiting(0, 1, false));
        assertTrue(transit.waiting(0, 20, true));
        assertTrue(transit.waiting(0, 60, false));
        assertFalse(transit.waiting(0, 100, true));
        assertFalse(transit.waiting(0, 200, true));
        assertFalse(transit.waiting(2, 201, false));
        assertTrue(transit.waiting(2, 202, true));
    }
}
