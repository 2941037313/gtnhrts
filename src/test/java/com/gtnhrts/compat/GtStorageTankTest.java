package com.gtnhrts.compat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GtStorageTankTest {
    @Test
    void onlyTopUpExistingTanksWhenTheWholeCellFits() {
        assertTrue(UnifiedStorageBridge.StandaloneFluidTankPolicy.fitsExistingFluid(15_750, 16_000, 250));
        assertFalse(UnifiedStorageBridge.StandaloneFluidTankPolicy.fitsExistingFluid(15_750, 16_000, 251));
        assertFalse(UnifiedStorageBridge.StandaloneFluidTankPolicy.fitsExistingFluid(0, 16_000, 1000));
        assertFalse(UnifiedStorageBridge.StandaloneFluidTankPolicy.fitsExistingFluid(
                Integer.MAX_VALUE - 1, Integer.MAX_VALUE, 1000));
    }

    @Test
    void standaloneTanksExcludeProcessingMachinesAndPipes() {
        String iron = "com.indemnity83.irontank.tile.TileIronTank";
        String eio = "crazypants.enderio.machine.tank.TileTank";
        assertTrue(UnifiedStorageBridge.StandaloneFluidTankPolicy.isStandaloneFluidTankClass(iron));
        assertTrue(UnifiedStorageBridge.StandaloneFluidTankPolicy.isBuildCraftColumnTankClass(iron));
        assertTrue(UnifiedStorageBridge.StandaloneFluidTankPolicy.isStandaloneFluidTankClass(eio));
        assertFalse(UnifiedStorageBridge.StandaloneFluidTankPolicy.isBuildCraftColumnTankClass(eio));
        assertFalse(UnifiedStorageBridge.StandaloneFluidTankPolicy.isStandaloneFluidTankClass(
                "crazypants.enderio.machine.vat.TileVat"));
        assertFalse(UnifiedStorageBridge.StandaloneFluidTankPolicy.isStandaloneFluidTankClass(
                "buildcraft.transport.TileGenericPipe"));
    }

    @Test
    void recognizesTieredAndDigitalStorageButNotMachinesOrHatches() {
        assertTrue(GtStorageTank.isStorageBase("gtPlusPlus.xmod.gregtech.common.tileentities.storage.MTETieredTank"));
        assertTrue(GtStorageTank.isStorageBase("gregtech.common.tileentities.storage.MTEDigitalTankBase"));
        assertFalse(GtStorageTank.isStorageBase("gregtech.api.metatileentity.implementations.MTEBasicTank"));
        assertFalse(GtStorageTank.isStorageBase("gregtech.api.metatileentity.implementations.MTEHatchInput"));
        assertFalse(GtStorageTank.supports(Object.class));
    }

    @Test
    void bothDigitalTankVoidModesAndUnverifiedCapacityPreventRefill() {
        assertTrue(GtStorageTank.safeForRefill(false, false, 4_000_000, 4_000_000));
        assertFalse(GtStorageTank.safeForRefill(true, false, 4_000_000, 4_000_000));
        assertFalse(GtStorageTank.safeForRefill(false, true, 4_000_000, 4_000_000));
        assertFalse(GtStorageTank.safeForRefill(false, false, 4_000_000, Integer.MAX_VALUE));
    }

    @Test
    void excludesTheDisplayAndCircuitSlots() {
        assertTrue(GtStorageTank.isContainerSlot(0));
        assertTrue(GtStorageTank.isContainerSlot(1));
        assertFalse(GtStorageTank.isContainerSlot(2));
        assertFalse(GtStorageTank.isContainerSlot(-1));
    }

    @Test
    void rejectsUnsyncedEmptyTankReadingsSoCachedFluidIsNotWiped() {
        assertFalse(GtStorageTank.canAcceptSnapshot(false, false, false));
        assertFalse(GtStorageTank.canAcceptSnapshot(true, false, false));
        assertTrue(GtStorageTank.canAcceptSnapshot(true, true, false));
        assertTrue(GtStorageTank.canAcceptSnapshot(false, false, true));
        assertTrue(GtStorageTank.canAcceptSnapshot(true, false, true));
    }
}
