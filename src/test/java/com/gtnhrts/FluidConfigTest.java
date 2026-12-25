package com.gtnhrts;

import net.minecraftforge.common.config.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FluidConfigTest {
    private final boolean reclaim = RtsConfig.recoverStoredCells;
    private final boolean allowEmpty = RtsConfig.useEmptyFluidTanks;

    @AfterEach void restore() {
        RtsConfig.recoverStoredCells = reclaim;
        RtsConfig.useEmptyFluidTanks = allowEmpty;
    }

    @Test void defaultsDoNotRecreateTheFluidSettingsPageOrClaimAnEmptyTank() {
        var cfg = new Configuration();
        RtsConfig.readLegacyFluidPermissions(cfg);
        assertFalse(cfg.hasCategory("fluids"));
        assertTrue(RtsConfig.recoverStoredCells);
        assertFalse(RtsConfig.useEmptyFluidTanks);
    }

    @Test void oldRestrictionsAreRespectedWithoutOverwritingSavedValues() {
        var cfg = new Configuration();
        cfg.get("fluids", "useEmptyFluidTanks", false).set(true);
        cfg.get("fluids", "recycleFluidCells", true).set(false);
        cfg.get("fluids", "disposableFluidNames", new String[]{"steam"});
        RtsConfig.readLegacyFluidPermissions(cfg);
        assertFalse(RtsConfig.recoverStoredCells);
        assertFalse(RtsConfig.useEmptyFluidTanks);
        assertTrue(cfg.get("fluids", "useEmptyFluidTanks", false).getBoolean());
        assertArrayEquals(new String[]{"steam"}, cfg.get("fluids", "disposableFluidNames", new String[0]).getStringList());
        cfg.get("fluids", "recycleFluidCells", true).set(true);
        RtsConfig.readLegacyFluidPermissions(cfg);
        assertTrue(RtsConfig.recoverStoredCells);
        assertTrue(RtsConfig.useEmptyFluidTanks);
        RtsConfig.readLegacyFluidPermissions(new Configuration());
        assertFalse(RtsConfig.useEmptyFluidTanks);
    }
}
