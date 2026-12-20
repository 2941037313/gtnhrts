package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StationHintTest {
    @Test
    void storageOnlyAndMissingBlastPortsHaveDifferentHints(@TempDir Path dir) {
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("ebf.properties").toFile());
        var pos = new BlockPos3(2, 64, 3);
        String map = "gt.recipe.blastfurnace";
        var recipe = new RecipeStep("hot", RecipeStep.Kind.GT_MACHINE, map, 3, -1, 20,
                List.of(com.gtnhrts.production.recipe.IngredientSpec.consumed(ItemKey.of("test:dust"), 1)),
                List.of(), false, ItemKey.of("test:ingot"), 1, List.of());
        var furnace = WorldStation.gtMultiblock(pos, map, "EBF", 3, 1000, 1801, false, List.of(),
                List.of(), List.of(pos.offset(1, 0, 0)), List.of(pos.offset(0, 0, 1)), List.of());
        access.setMachineMode(StorageAccessConfig.MachineMode.WHITELIST);
        access.addWhitelistBlock(pos);
        String storage = RecipeTreeCanvas.stationHint(recipe, List.of(furnace), access, pos);
        assertTrue(storage.contains("仓储") || storage.contains("storage"), storage);
        access.setMachineRule(pos, StorageAccessConfig.MachineRule.WHITELIST);
        String port = RecipeTreeCanvas.stationHint(recipe, List.of(furnace), access, pos);
        assertTrue(port.contains("输入总线") || port.contains("input bus"), port);
    }

    @Test
    void distinguishesMissingTierBlockedAndReady(@TempDir Path dir) {
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("test.properties").toFile());
        var pos = new BlockPos3(2, 64, 3);
        String map = "gt.recipe.fluidextractor";
        var recipe = new RecipeStep("test", RecipeStep.Kind.GT_MACHINE, map, 2, -1, 20,
                List.of(), List.of(), false, ItemKey.fluid("molten.cupronickel"), 144, List.of());
        var lv = WorldStation.gtMachine(pos, map, "LV", 1, 511, -1);
        var mv = WorldStation.gtMachine(pos, map, "MV", 2, 512, -1);
        String tier = RecipeTreeCanvas.stationHint(recipe, List.of(lv), access, pos);
        assertTrue(tier.contains("T1") && tier.contains("T2"), tier);
        String ready = RecipeTreeCanvas.stationHint(recipe, List.of(lv, mv), access, pos);
        assertNotEquals(tier, ready);
        access.setMachineRule(pos, StorageAccessConfig.MachineRule.BLACKLIST);
        String blocked = RecipeTreeCanvas.stationHint(recipe, List.of(mv), access, pos);
        assertNotEquals(ready, blocked);
        assertNotEquals(RecipeTreeCanvas.stationHint(recipe, List.of(), access, pos), blocked);
    }
}
