package com.gtnhrts.compat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GtStorageTankTest {
    @Test
    void recognizesTieredAndDigitalStorageButNotMachinesOrHatches() {
        assertTrue(GtStorageTank.isStorageBase("gtPlusPlus.xmod.gregtech.common.tileentities.storage.MTETieredTank"));
        assertTrue(GtStorageTank.isStorageBase("gregtech.common.tileentities.storage.MTEDigitalTankBase"));
        assertFalse(GtStorageTank.isStorageBase("gregtech.api.metatileentity.implementations.MTEBasicTank"));
        assertFalse(GtStorageTank.isStorageBase("gregtech.api.metatileentity.implementations.MTEHatchInput"));
        assertFalse(GtStorageTank.supports(Object.class));
    }

    @Test
    void excludesTheDisplayAndCircuitSlots() {
        assertTrue(GtStorageTank.isContainerSlot(0));
        assertTrue(GtStorageTank.isContainerSlot(1));
        assertFalse(GtStorageTank.isContainerSlot(2));
        assertFalse(GtStorageTank.isContainerSlot(-1));
    }
}
