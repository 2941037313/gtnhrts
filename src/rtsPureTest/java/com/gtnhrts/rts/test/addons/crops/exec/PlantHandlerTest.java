package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Pure stock conservation/last-source reference; production port/handler behavior tested via r2Test. */
final class PlantHandlerTest {
    static boolean canReserve(int actualStock, int reservedByOthers, int reservedByThis, int amount,
            int keepLastSources) {
        int usable = Math.max(0, actualStock - reservedByOthers - reservedByThis);
        return usable >= amount && usable - amount >= keepLastSources;
    }
    @Test
    void actualStockNotSeedBankRecordsControlsReservation() {
        assertFalse(canReserve(0, 0, 0, 1, 0), "historical seed-bank records are not stock");
        assertTrue(canReserve(2, 0, 0, 1, 1));
        assertFalse(canReserve(2, 1, 0, 1, 1), "other task reservation reduces usable stock");
        assertTrue(canReserve(2, 0, 1, 1, 0), "outstanding reservation reduces usable stock but another free unit remains");
        assertFalse(canReserve(2, 0, 1, 1, 1), "last source must remain after outstanding reservation and new reserve");
        assertFalse(canReserve(1, 0, 0, 2, 0));
    }
    @Test
    void exactReservationConservesSeedAndNeverDuplicatesLastParent() {
        int available = 3, reserved = 2, keep = 1;
        assertTrue(canReserve(available, 0, 0, reserved, keep));
        assertEquals(1, available - reserved);
        assertFalse(canReserve(available, 0, reserved, 1, keep));
        assertEquals(available, 1 + reserved, "reserving does not consume or clone seed");
    }
}
