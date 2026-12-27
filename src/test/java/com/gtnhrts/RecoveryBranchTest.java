package com.gtnhrts;

import com.gtnhrts.production.execution.JobRecoveryManager;
import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RecoveryBranchTest {
    private static final class MapRecipeSource implements IRecipeSource {
        private final Map<String, List<RecipeStep>> byReg = new HashMap<>();

        void add(RecipeStep step) {
            byReg.computeIfAbsent(step.primaryOutput.registryId, k -> new ArrayList<>()).add(step);
        }

        @Override
        public List<RecipeStep> findRecipesProducing(ItemKey target) {
            if (target == null) return Collections.emptyList();
            List<RecipeStep> raw = byReg.get(target.registryId);
            if (raw == null) return Collections.emptyList();
            List<RecipeStep> out = new ArrayList<>();
            for (RecipeStep s : raw) {
                if (s.primaryOutput.matches(target) || target.matches(s.primaryOutput)) {
                    out.add(s);
                }
            }
            return out;
        }
    }

    private static final class CableMotorFixture {
        final ItemKey tinIngot = ItemKey.of("gregtech:gt.metaitem.01", 11057, "锡锭");
        final ItemKey tinWire = ItemKey.of("gregtech:gt.blockmachines", 1240, "1x锡导线");
        final ItemKey rubberBar = ItemKey.of("gregtech:gt.metaitem.01", 11880, "橡胶条");
        final ItemKey rubberSheet = ItemKey.of("gregtech:gt.metaitem.01", 17880, "橡胶板");
        final ItemKey moltenRubber = ItemKey.fluid("molten.rubber", "熔融橡胶");
        final ItemKey tinCable = ItemKey.of("gregtech:gt.blockmachines", 1246, "1x锡线缆");
        final ItemKey copperWire = ItemKey.of("gregtech:gt.blockmachines", 1360, "1x铜导线");
        final ItemKey lvMotor = ItemKey.of("gregtech:gt.metaitem.01", 32600, "电动马达(LV)");

        final RecipeStep wiremillTinWire = new RecipeStep(
                "gt:wiremill:tin_wire", RecipeStep.Kind.GT_MACHINE, "gt.recipe.wiremill",
                1, 1, 20,
                List.of(IngredientSpec.consumed(tinIngot, 1)),
                List.of(), false, tinWire, 2, List.of());

        final RecipeStep cableFluidAssembler = new RecipeStep(
                "gt:assembler:tin_cable_fluid", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, 24, 40,
                List.of(IngredientSpec.consumed(tinWire, 1), IngredientSpec.consumed(moltenRubber, 144)),
                List.of(), false, tinCable, 1, List.of());

        final RecipeStep cableSheetCrafting = new RecipeStep(
                "craft:tin_cable_sheet", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1,
                List.of(IngredientSpec.consumed(tinWire, 1), IngredientSpec.consumed(rubberSheet, 1)),
                List.of(IngredientSpec.consumed(tinWire, 1), IngredientSpec.consumed(rubberSheet, 1)),
                false, tinCable, 1, List.of());

        final RecipeStep extractMoltenRubber = new RecipeStep(
                "gt:fluidextractor:rubber", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                1, -1, 30,
                List.of(IngredientSpec.consumed(rubberBar, 1)),
                List.of(), false, moltenRubber, 144, List.of());

        final RecipeStep craftLvMotor = new RecipeStep(
                "craft:lv_motor", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1,
                List.of(IngredientSpec.consumed(tinCable, 2), IngredientSpec.consumed(copperWire, 4)),
                List.of(), false, lvMotor, 1, List.of());

        final List<WorldStation> allStations = List.of(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Crafting Table"),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.wiremill", "Wiremill", 1, 351, 1),
                WorldStation.gtMachine(new BlockPos3(4, 64, 0), "gt.recipe.assembler", "Assembler", 1, 211, 24),
                WorldStation.gtMachine(new BlockPos3(6, 64, 0), "gt.recipe.fluidextractor", "Fluid Extractor", 1, 361, -1));

        final MapRecipeSource source = new MapRecipeSource();

        CableMotorFixture() {
            source.add(wiremillTinWire);
            source.add(cableFluidAssembler);
            source.add(cableSheetCrafting);
            source.add(extractMoltenRubber);
            source.add(craftLvMotor);
        }
    }

    @Test
    void inProgressFluidRubberCableBranchPreservedOnRetryWithRubberSheetsAdded() {
        CableMotorFixture f = new CableMotorFixture();
        ProductionQueue queue = new ProductionQueue();
        String motorPin = PinnedRecipeSpec.encodeIndexedChoice(f.craftLvMotor);
        int idx = queue.addNewEntryWithPinnedRecipe(f.lvMotor, null, 2, motorPin);
        ProductionQueue.QueueEntry entry = queue.getEntries().get(idx);

        // 开工库存：只有熔融橡胶 2016L、锡锭 8、铜导线 8（没有橡胶板），自动选出「组装机液体橡胶做锡线缆」
        Map<ItemKey, Integer> startStock = new LinkedHashMap<>();
        startStock.put(f.tinIngot, 8);
        startStock.put(f.copperWire, 8);
        startStock.put(f.moltenRubber, 2016);

        Map<String, String> startPins = queue.getEffectivePinnedRecipes(entry);
        ProductionPlan initialPlan = ProductionPlanner.plan(
                f.lvMotor, 2, true, startStock, f.allStations, f.source, startPins);
        assertTrue(initialPlan.success, initialPlan.summary);
        ProductionPlan.PlannedStage initialCableStage = initialPlan.stages.stream()
                .filter(s -> f.cableFluidAssembler.recipeId.equals(s.recipe.recipeId))
                .findFirst().orElse(null);
        assertNotNull(initialCableStage, "Initial plan should choose fluid-rubber assembler cable");
        assertEquals(4, initialCableStage.batches);

        Map<String, String> committed = JobRecoveryManager.collectPlanBranchPins(initialPlan, startPins);
        assertTrue(committed.containsKey(f.tinCable.canonicalKey()), "Committed branches must lock tin cable");
        assertTrue(PinnedRecipeSpec.matchesExactRecipe(f.cableFluidAssembler, committed.get(f.tinCable.canonicalKey())));
        assertTrue(committed.containsKey(f.tinWire.canonicalKey()), "Committed branches must lock tin wire");

        // 模拟任务取货前暂停/卡住，随后背包中出现 16 张橡胶板（并已有 1 根锡线缆、1 根锡导线在手），保留 2016L 熔融橡胶并继续
        Map<ItemKey, Integer> resumeStock = new LinkedHashMap<>();
        resumeStock.put(f.tinIngot, 8);
        resumeStock.put(f.tinWire, 1);
        resumeStock.put(f.tinCable, 1);
        resumeStock.put(f.copperWire, 8);
        resumeStock.put(f.moltenRubber, 2016);
        resumeStock.put(f.rubberSheet, 16);

        // 验证绑定恢复上下文后，队列预览与恢复规划共享同一已承诺分支
        queue.bindRecoveryContext(row -> row == entry
                ? new ProductionQueue.RecoveryPinContext(startPins, Map.of(), committed) : null);
        Map<String, String> previewPins = queue.getEffectivePinnedRecipes(entry);
        Map<String, String> recoveryPins = queue.resolveRecoveryPins(entry, startPins, Map.of(), committed);
        assertEquals(recoveryPins, previewPins);

        ProductionPlan resumedPlan = ProductionPlanner.plan(
                f.lvMotor, 2, true, resumeStock, f.allStations, f.source, recoveryPins);
        assertTrue(resumedPlan.success, resumedPlan.summary);
        ProductionPlan.PlannedStage resumedCableStage = resumedPlan.stages.stream()
                .filter(s -> f.cableFluidAssembler.recipeId.equals(s.recipe.recipeId))
                .findFirst().orElse(null);
        assertNotNull(resumedCableStage,
                "Resumed plan must stay on fluid-rubber assembler cable even when rubber sheets are in inventory");
        assertEquals(3, resumedCableStage.batches,
                "Cable stage should dynamically adjust batches from 4 to 3 for existing 1x tin cable");
        assertFalse(resumedPlan.stages.stream().anyMatch(s -> f.cableSheetCrafting.recipeId.equals(s.recipe.recipeId)),
                "Resumed plan must NOT silently switch to rubber sheet crafting");
        // 核验锡导线批次同样按剩余库存动态减量：3 根线缆只需再补 2 根导线（1 批线材轧机）
        ProductionPlan.PlannedStage wireStage = resumedPlan.stages.stream()
                .filter(s -> f.wiremillTinWire.recipeId.equals(s.recipe.recipeId))
                .findFirst().orElse(null);
        assertNotNull(wireStage);
        assertEquals(1, wireStage.batches, "Wire stage should dynamically adjust batches from 2 to 1 for existing 1x tin wire");
    }

    @Test
    void missingFluidRubberOrMissingAssemblerPromptsUnderCommittedBranchWithoutSwitchingToSheet() {
        CableMotorFixture f = new CableMotorFixture();
        ProductionQueue queue = new ProductionQueue();
        String motorPin = PinnedRecipeSpec.encodeIndexedChoice(f.craftLvMotor);
        int idx = queue.addNewEntryWithPinnedRecipe(f.lvMotor, null, 1, motorPin);
        ProductionQueue.QueueEntry entry = queue.getEntries().get(idx);

        Map<ItemKey, Integer> startStock = Map.of(
                f.tinIngot, 4,
                f.copperWire, 4,
                f.moltenRubber, 2016);
        Map<String, String> startPins = queue.getEffectivePinnedRecipes(entry);
        ProductionPlan initialPlan = ProductionPlanner.plan(
                f.lvMotor, 1, true, startStock, f.allStations, f.source, startPins);
        assertTrue(initialPlan.success, initialPlan.summary);
        Map<String, String> committed = JobRecoveryManager.collectPlanBranchPins(initialPlan, startPins);

        Map<String, String> recoveryPins = queue.resolveRecoveryPins(entry, startPins, Map.of(), committed);

        // 开工用的现货已耗尽。后加的橡胶条和橡胶板都不能触发新分支。
        assertTrue(ProductionQueue.stockOnly(recoveryPins, f.moltenRubber));
        Map<ItemKey, Integer> noFluidStock = Map.of(
                f.tinIngot, 4,
                f.copperWire, 4,
                f.rubberBar, 8,
                f.rubberSheet, 16);
        ProductionPlan missingFluidPlan = ProductionPlanner.plan(
                f.lvMotor, 1, true, noFluidStock, f.allStations, f.source, recoveryPins);
        assertFalse(missingFluidPlan.success, "Must fail under committed fluid-rubber branch instead of switching to sheet");
        assertFalse(missingFluidPlan.stages.stream().anyMatch(s -> f.cableSheetCrafting.recipeId.equals(s.recipe.recipeId)));
        assertTrue(missingFluidPlan.missing.stream().anyMatch(m ->
                        !m.stationMissing && f.moltenRubber.equals(m.item) && m.missingCount == 288),
                "Missing diagnostics should point to fluid rubber supply, got: " + missingFluidPlan.missing);

        // 场景 B：组装机缺失/离线，即使工作台与 16 张橡胶板都在场也必须提示缺组装机，绝不改走工作台橡胶板！
        List<WorldStation> noAssemblerStations = List.of(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Crafting Table"),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.wiremill", "Wiremill", 1, 351, 1));
        Map<ItemKey, Integer> fullWithSheetStock = Map.of(
                f.tinIngot, 4,
                f.copperWire, 4,
                f.moltenRubber, 2016,
                f.rubberSheet, 16);
        ProductionPlan missingMachinePlan = ProductionPlanner.plan(
                f.lvMotor, 1, true, fullWithSheetStock, noAssemblerStations, f.source, recoveryPins);
        assertFalse(missingMachinePlan.success, "Must fail when committed assembler is missing");
        assertTrue(missingMachinePlan.missing.stream().anyMatch(m -> m.stationMissing),
                "Missing diagnostics should report missing machine, got: " + missingMachinePlan.missing);
    }

    @Test
    void explicitManualReselectionStockOnlyAndClearOverrideCommittedBranch() {
        CableMotorFixture f = new CableMotorFixture();
        ProductionQueue queue = new ProductionQueue();
        String motorPin = PinnedRecipeSpec.encodeIndexedChoice(f.craftLvMotor);
        int idx = queue.addNewEntryWithPinnedRecipe(f.lvMotor, null, 1, motorPin);
        ProductionQueue.QueueEntry entry = queue.getEntries().get(idx);

        Map<ItemKey, Integer> startStock = Map.of(
                f.tinIngot, 4,
                f.copperWire, 4,
                f.moltenRubber, 2016);
        Map<String, String> startPins = queue.getEffectivePinnedRecipes(entry);
        ProductionPlan initialPlan = ProductionPlanner.plan(
                f.lvMotor, 1, true, startStock, f.allStations, f.source, startPins);
        assertTrue(initialPlan.success);
        Map<String, String> committed = JobRecoveryManager.collectPlanBranchPins(initialPlan, startPins);

        // 1. 暂停后显式把熔融橡胶标为「只用库存」：即使有流体提取机和橡胶条，也不补做熔融橡胶，也不把线缆切去橡胶板
        entry.setStockOnly(f.moltenRubber, true);
        Map<String, String> stockOnlyPins = queue.resolveRecoveryPins(entry, startPins, Map.of(), committed);
        assertTrue(ProductionQueue.stockOnly(stockOnlyPins, f.moltenRubber));
        Map<ItemKey, Integer> onlyRubberBarsAndSheets = Map.of(
                f.tinIngot, 4,
                f.copperWire, 4,
                f.rubberBar, 8,
                f.rubberSheet, 16);
        ProductionPlan stockOnlyPlan = ProductionPlanner.plan(
                f.lvMotor, 1, true, onlyRubberBarsAndSheets, f.allStations, f.source, stockOnlyPins);
        assertFalse(stockOnlyPlan.success, "Stock-only molten rubber with 0 fluid must fail instead of extracting or switching");
        assertTrue(stockOnlyPlan.missing.stream().anyMatch(m -> !m.stationMissing && f.moltenRubber.equals(m.item)));

        // 2. 改回「允许补做」后，仍走流体橡胶装配机分支并从橡胶条自动提取熔融橡胶
        entry.setStockOnly(f.moltenRubber, false);
        Map<String, String> allowCraftPins = queue.resolveRecoveryPins(entry, startPins, Map.of(), committed);
        assertFalse(ProductionQueue.stockOnly(allowCraftPins, f.moltenRubber));
        ProductionPlan allowCraftPlan = ProductionPlanner.plan(
                f.lvMotor, 1, true, onlyRubberBarsAndSheets, f.allStations, f.source, allowCraftPins);
        assertTrue(allowCraftPlan.success, allowCraftPlan.summary);
        assertTrue(allowCraftPlan.stages.stream().anyMatch(s -> f.cableFluidAssembler.recipeId.equals(s.recipe.recipeId)));
        assertTrue(allowCraftPlan.stages.stream().anyMatch(s -> f.extractMoltenRubber.recipeId.equals(s.recipe.recipeId)));

        // 3. 暂停后玩家明确手动把锡线缆重选为「工作台橡胶板」：必须立即覆盖旧分支生效！
        String sheetPin = PinnedRecipeSpec.encodeIndexedChoice(f.cableSheetCrafting);
        entry.setRoutePin(f.tinCable, sheetPin);
        Map<String, String> reselectedPins = queue.resolveRecoveryPins(entry, startPins, Map.of(), committed);
        ProductionPlan reselectedPlan = ProductionPlanner.plan(
                f.lvMotor, 1, true, onlyRubberBarsAndSheets, f.allStations, f.source, reselectedPins);
        assertTrue(reselectedPlan.success, reselectedPlan.summary);
        assertTrue(reselectedPlan.stages.stream().anyMatch(s -> f.cableSheetCrafting.recipeId.equals(s.recipe.recipeId)),
                "Explicit manual re-selection to rubber sheet must take effect");
        assertFalse(reselectedPlan.stages.stream().anyMatch(s -> f.cableFluidAssembler.recipeId.equals(s.recipe.recipeId)));

        // 4. 明确清除本单手选（setRoutePin(item, null)）：不再强制锁定旧 committed 分支
        entry.setRoutePin(f.tinCable, null);
        Map<String, String> clearedPins = queue.resolveRecoveryPins(entry, startPins, Map.of(), committed);
        assertNull(clearedPins.get(f.tinCable.canonicalKey()), "Explicit clear must remove committed lock on that item");
    }

    @Test
    void committedRecipesSurviveDiskRestartAndRemainBackwardCompatibleWithOldSaves(@TempDir Path tempDir) throws Exception {
        CableMotorFixture f = new CableMotorFixture();
        String cablePin = PinnedRecipeSpec.encodeIndexedChoice(f.cableFluidAssembler);
        String wirePin = PinnedRecipeSpec.encodeIndexedChoice(f.wiremillTinWire);
        String motorPin = PinnedRecipeSpec.encodeIndexedChoice(f.craftLvMotor);

        // 1. 新快照写入并重启重读：committedRecipes / recipePins / confirmedRecipes 完整无损往返
        File snapFile = tempDir.resolve("recovery_new.properties").toFile();
        JobRecoveryManager.RecoverySnapshot original = new JobRecoveryManager.RecoverySnapshot(
                f.lvMotor, 4, 0, true, List.of(new BlockPos3(4, 64, 0)), 123456L,
                Map.of(f.lvMotor.canonicalKey(), motorPin),
                Map.of(f.tinWire.canonicalKey(), wirePin),
                Map.of(f.tinCable.canonicalKey(), cablePin, f.tinWire.canonicalKey(), wirePin))
                .bind("11111111-2222-3333-4444-555555555555");
        JobRecoveryManager.writeSnapshot(snapFile, original);

        JobRecoveryManager.RecoverySnapshot reloaded = JobRecoveryManager.readSnapshot(snapFile);
        assertNotNull(reloaded);
        assertEquals(original.entryId, reloaded.entryId);
        assertEquals(original.target, reloaded.target);
        assertEquals(original.originalCount, reloaded.originalCount);
        assertEquals(original.recipePins, reloaded.recipePins);
        assertEquals(original.confirmedRecipes, reloaded.confirmedRecipes);
        assertEquals(original.committedRecipes, reloaded.committedRecipes);

        // 2. 旧存档（无 committed.* 字段）兼容读取，且即使旧快照只有 confirmedRecipes 也能在恢复时保留已确认分支
        File legacySnapFile = tempDir.resolve("recovery_legacy.properties").toFile();
        String legacyProps = String.join("\n",
                "entryId=aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                "registryId=" + f.lvMotor.registryId,
                "meta=" + f.lvMotor.meta,
                "displayName=" + f.lvMotor.displayName,
                "originalCount=2",
                "baselineInvCount=0",
                "queueMode=false",
                "confirmedOutput=0",
                "fluidCount=0",
                "deliveries=0",
                "savedAtMs=999",
                "hasRecipePins=true",
                "pin." + f.lvMotor.canonicalKey().replace(":", "\\:") + "=" + motorPin.replace(":", "\\:").replace("=", "\\="),
                "confirmed." + f.tinCable.canonicalKey().replace(":", "\\:") + "=" + cablePin.replace(":", "\\:").replace("=", "\\="),
                "inFlightMachines=");
        Files.writeString(legacySnapFile.toPath(), legacyProps, StandardCharsets.UTF_8);

        JobRecoveryManager.RecoverySnapshot legacy = JobRecoveryManager.readSnapshot(legacySnapFile);
        assertNotNull(legacy, "Legacy snapshot without committed.* must load cleanly");
        assertTrue(legacy.committedRecipes.isEmpty());
        assertEquals(cablePin, legacy.confirmedRecipes.get(f.tinCable.canonicalKey()));

        ProductionQueue queue = new ProductionQueue();
        int idx = queue.addNewEntryWithPinnedRecipe(f.lvMotor, null, 2, motorPin);
        Map<String, String> legacyRecoveryPins = queue.resolveRecoveryPins(
                queue.getEntries().get(idx), legacy.recipePins, legacy.confirmedRecipes, legacy.committedRecipes);
        assertEquals(cablePin, legacyRecoveryPins.get(f.tinCable.canonicalKey()),
                "Legacy recovery snapshot must preserve confirmed recipe branch even when entry != null");

        // 3. 队列 JSON 持久化：旧格式（无 cleared 字段）与新格式（带 cleared 字段）均能正常加载
        File legacyQueueFile = tempDir.resolve("legacy_queue.json").toFile();
        String legacyJson = """
                {
                  "version": 1,
                  "selected": 0,
                  "rows": [
                    {
                      "id": "11111111-2222-3333-4444-555555555555",
                      "target": "gregtech:gt.metaitem.01@32600",
                      "display": "LV Motor",
                      "count": 2,
                      "manual": false,
                      "pins": {}
                    }
                  ]
                }
                """;
        Files.writeString(legacyQueueFile.toPath(), legacyJson, StandardCharsets.UTF_8);
        ProductionQueue loadedLegacyQueue = new ProductionQueue();
        loadedLegacyQueue.useQueueWorld(legacyQueueFile);
        assertEquals(1, loadedLegacyQueue.size());
        assertTrue(loadedLegacyQueue.getEntries().get(0).clearedRouteKeys().isEmpty());

        // 明确清除标记在队列刷盘重启后同样保留
        loadedLegacyQueue.getEntries().get(0).setRoutePin(f.tinCable, null);
        loadedLegacyQueue.flushQueue();
        ProductionQueue reloadedQueue = new ProductionQueue();
        reloadedQueue.useQueueWorld(legacyQueueFile);
        assertEquals(1, reloadedQueue.size());
        assertTrue(reloadedQueue.getEntries().get(0).clearedRouteKeys().contains(f.tinCable.canonicalKey()));

        // 4. 多波次合并：早先波次已承诺的子分支（如已做完的锡导线）在后续波次重算后继续保留；已清除键则被剔除
        Map<String, String> merged = JobRecoveryManager.mergeCommittedRecipes(
                Map.of(f.tinWire.canonicalKey(), wirePin, f.tinCable.canonicalKey(), cablePin),
                Map.of(f.tinCable.canonicalKey(), cablePin),
                Map.of(),
                Set.of());
        assertEquals(wirePin, merged.get(f.tinWire.canonicalKey()));
        assertEquals(cablePin, merged.get(f.tinCable.canonicalKey()));

        Map<String, String> mergedAfterClear = JobRecoveryManager.mergeCommittedRecipes(
                Map.of(f.tinWire.canonicalKey(), wirePin, f.tinCable.canonicalKey(), cablePin),
                Map.of(),
                Map.of(),
                Set.of(f.tinCable.canonicalKey()));
        assertEquals(wirePin, mergedAfterClear.get(f.tinWire.canonicalKey()));
        assertFalse(mergedAfterClear.containsKey(f.tinCable.canonicalKey()));
    }
}
