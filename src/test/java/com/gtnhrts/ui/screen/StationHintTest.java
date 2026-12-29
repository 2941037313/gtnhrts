package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StationHintTest {
    @Test void hoverSeparatesStockShortcutsAndMachineDiagnostics() {
        String map = "gt.recipe.fluidextractor";
        var product = ItemKey.of("test:plate", 0, "钢板");
        var recipe = new RecipeStep("plate", RecipeStep.Kind.GT_MACHINE, map, 3, 1, 20,
                List.of(), List.of(), false, product, 1, List.of());
        var missing = new RecipeTreeNode(product, 70, 64, 6, recipe, null, 6, false, true,
                "缺少流体固化器 (T3+)", List.of());
        String reason = "该做法需 HV T3，可用同类机器最高 MV T2";
        assertEquals(List.of(reason), RecipeTreeCanvas.processDetails(missing, reason));
        assertEquals("库存 64 · 本步取用 64", RecipeTreeCanvas.stockLine(missing, 64, false));
        var machine = WorldStation.gtMachine(new BlockPos3(3, 4, 5), map, "提取机", 3, 512, -1);
        var matched = new RecipeTreeNode(product, 6, 0, 6, recipe, machine, 6, false, false, "", List.of());
        assertEquals(List.of("提取机 · " + machine.pos, "HV · 电路 1"), RecipeTreeCanvas.processDetails(matched, ""));
        assertEquals("库存 0", RecipeTreeCanvas.stockLine(matched, 0, false));
        assertEquals("左键切做法 · Shift+左键换下一种", RecipeTreeCanvas.shortcuts(true, true, true, true, true));
        assertEquals("左键选做法 · R 查配方 / U 查用途", RecipeTreeCanvas.shortcuts(false, true, false, false, true));
        assertEquals("左键选做法 · 右键展开/收起 · R 查配方 / U 查用途",
                RecipeTreeCanvas.shortcuts(false, true, true, false, false));
    }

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
