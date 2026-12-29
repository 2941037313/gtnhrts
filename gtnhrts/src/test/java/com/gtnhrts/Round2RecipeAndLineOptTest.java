package com.gtnhrts;

import com.gtnhrts.compat.FindItBridge;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.actions.ChestIndexAction;
import com.gtnhrts.production.execution.actions.CraftStationAction;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.ProductionLineAction;
import com.gtnhrts.production.execution.actions.StorageDepositAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.execution.actions.TinkersCraftAction;
import com.gtnhrts.production.execution.actions.TinkersSmelteryAction;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge;
import com.gtnhrts.production.lines.VirtualMachineShadow;
import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ReachabilityMap;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第 2 轮配方引擎、匠魂冶炼炉/铸模/箭矢、产线执行器、虚拟机影子模拟器、
 * 生产队列、生产任务及箱子索引动作修复的纯 Java 无头 JUnit 5 回归测试套件。
 *
 * <p>严格零 Minecraft、LWJGL 或可选模组编译期类导入依赖。</p>
 */
class Round2RecipeAndLineOptTest {

    @Test
    void actualStockRemainsReachableWhenMissingFromTheCompiledGraph() {
        ItemKey item = ItemKey.of("test:gem", 3, "Gem");
        ReachabilityMap result = new InGameRecipeSource.GraphBuilder().build("empty")
                .propagate(Collections.singletonMap(item, 9));
        assertEquals(0, result.getDepth(item));
        assertEquals(0, result.getDepth(ItemKey.of("test:gem", ItemKey.WILDCARD_META, "Any gem")));
        assertEquals(-1, result.getDepth(ItemKey.of("test:gem", 2, "Other gem")));
    }

    @Test
    void testFileHasZeroMinecraftLwjglOrCompileOnlyModImports() throws Exception {
        Path self = Paths.get("src/test/java/com/gtnhrts/Round2RecipeAndLineOptTest.java");
        if (!Files.exists(self)) return;
        for (String line : Files.readAllLines(self, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("import ")) continue;
            assertFalse(trimmed.contains("net.minecraft."), "Forbidden Minecraft import: " + trimmed);
            assertFalse(trimmed.contains("org.lwjgl."), "Forbidden LWJGL import: " + trimmed);
            assertFalse(trimmed.contains("gregtech."), "Forbidden compileOnly mod import: " + trimmed);
            assertFalse(trimmed.contains("tconstruct."), "Forbidden compileOnly mod import: " + trimmed);
            assertFalse(trimmed.contains("appeng."), "Forbidden compileOnly mod import: " + trimmed);
            assertFalse(trimmed.contains("codechicken."), "Forbidden compileOnly mod import: " + trimmed);
        }
    }

    @Test
    void inGameRecipeSourceRecycleSanitizerAndDiffFluidExpansionAndCompiledGraph() {
        // 1. 命名空间剥离与回收配方子串清洗（绝不误伤铁路模组、板栗、南瓜、纤维素或致密矿石！）
        assertEquals("brick.abyssal", InGameRecipeSource.stripModNamespace("Railcraft:brick.abyssal"));
        assertFalse(InGameRecipeSource.isUndesirableRecycleInputToken("Railcraft:brick.abyssal Abyssal Stone", false),
                "Railcraft modid must not trigger 'rail' recycle ban");
        assertFalse(InGameRecipeSource.isUndesirableRecycleInputToken("Forestry:logChestnut Chestnut Wood", false),
                "Chestnut must not trigger 'chest' recycle ban");
        assertFalse(InGameRecipeSource.isUndesirableRecycleInputToken("minecraft:pumpkin Pumpkin", false),
                "Pumpkin must not trigger 'pump' recycle ban");
        assertFalse(InGameRecipeSource.isUndesirableRecycleInputToken("gregtech:dustCellulose Cellulose", false),
                "Cellulose must not trigger 'cell' recycle ban");
        assertFalse(InGameRecipeSource.isUndesirableRecycleInputToken("oreDenseIron Dense Iron Ore", false),
                "oreDense* must normalize to raw ore instead of 'dense' plate recycle ban");

        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("plateDouble"));
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("gearGtSmall"));
        assertFalse(InGameRecipeSource.isRawOrNaturalPrefix("plate"));
        assertTrue(InGameRecipeSource.isRawOrNaturalPrefix("crushedPurified"));
        assertTrue(InGameRecipeSource.isLegitForwardCrushInput("Railcraft:brick.abyssal", 0));
        assertFalse(InGameRecipeSource.isLegitForwardCrushInput("gregtech:gt.metaitem.01", 17032));

        // 2. expandDiffAmountFluidVariants 在展开不同流体量变体时完整保留多流体 GT 配方的第 2、3 路流体输入！
        ItemKey solderLead = ItemKey.fluid("molten.lead", "Molten Lead");
        ItemKey solderTin = ItemKey.fluid("molten.tin", "Molten Tin");
        ItemKey solderAlloy = ItemKey.fluid("molten.solderingalloy", "Molten Soldering Alloy");
        ItemKey lubricant = ItemKey.fluid("lubricant", "Lubricant");
        List<IngredientSpec> complete = Arrays.asList(
                IngredientSpec.circuit(1),
                IngredientSpec.consumed(solderAlloy, 72),
                IngredientSpec.consumed(lubricant, 250)
        );
        List<List<IngredientSpec>> variants = InGameRecipeSource.expandDiffAmountFluidVariants(
                complete,
                Collections.singletonList(1),
                Collections.singletonList(Arrays.asList(
                        IngredientSpec.consumed(solderTin, 144),
                        IngredientSpec.consumed(solderLead, 288)
                ))
        );
        assertEquals(2, variants.size());
        for (List<IngredientSpec> v : variants) {
            assertEquals(3, v.size(), "Expanded :flalt variant must preserve 2nd fluid input (Lubricant)!");
            assertEquals(lubricant, v.get(2).alternatives.get(0));
            assertEquals(250, v.get(2).count);
        }
        assertEquals(144, variants.get(0).get(1).count);
        assertEquals(288, variants.get(1).get(1).count);

        // 3. CompiledReachabilityGraph 扁平 Horn-SAT 可达性传播、零输入被动产线规则与矿辞等价传递
        InGameRecipeSource.GraphBuilder gb = new InGameRecipeSource.GraphBuilder();
        ItemKey gtCopperIngot = new ItemKey("gregtech:gt.metaitem.01", 11035, "Copper Ingot",
                Collections.singleton("ingotCopper"));
        ItemKey forestryCopperIngot = new ItemKey("Forestry:ingotCopper", 0, "Copper Ingot",
                Collections.singleton("ingotCopper"));
        ItemKey copperPlate = ItemKey.of("gregtech:gt.metaitem.01", 17035, "Copper Plate");
        ItemKey passiveWater = ItemKey.fluid("water", "Water");
        ItemKey wetPlate = ItemKey.of("test:wet_copper_plate", 0, "Wet Copper Plate");

        int tokGtCu = gb.intern(gtCopperIngot.canonicalKey());
        int tokForCu = gb.intern(forestryCopperIngot.canonicalKey());
        int tokPlate = gb.intern(copperPlate.canonicalKey());
        int tokWater = gb.intern(passiveWater.canonicalKey());
        int tokWet = gb.intern(wetPlate.canonicalKey());

        gb.addRule(Collections.emptyList(), Collections.singletonList(tokWater));
        gb.addRule(Collections.singletonList(new int[]{tokGtCu}), Collections.singletonList(tokPlate));
        gb.addRule(Arrays.asList(new int[]{tokPlate}, new int[]{tokWater}), Collections.singletonList(tokWet));

        InGameRecipeSource.CompiledReachabilityGraph graph = gb.build("sig-v1");
        graph.registerOreTagMembers("ingotCopper",
                Arrays.asList(gtCopperIngot.canonicalKey(), forestryCopperIngot.canonicalKey()));

        ReachabilityMap rmap = graph.propagate(Collections.singletonMap(forestryCopperIngot, 8));
        assertTrue(rmap.isReachable(passiveWater), "0-input passive rule must be reachable at depth 1");
        assertEquals(0, rmap.getDepth(gtCopperIngot), "OreDict ingotCopper equivalence must seed GT Copper Ingot at depth 0");
        assertEquals(1, rmap.getDepth(copperPlate));
        assertEquals(2, rmap.getDepth(wetPlate));
    }

    @Test
    void tinkersSmelteryReactiveAlloyGuardCastTemplateSafetyArrowShaftAndSafeSnapshot() {
        // 1. 匠魂冶炼炉易反应合金防误熔守卫（纯数据规则 + 兜底规则）
        List<TinkersRecipeBridge.AlloyReactionRule> rules = Arrays.asList(
                new TinkersRecipeBridge.AlloyReactionRule("molten.bronze", Arrays.asList("molten.copper", "molten.tin")),
                new TinkersRecipeBridge.AlloyReactionRule("molten.manyullyn", Arrays.asList("molten.cobalt", "molten.ardite")),
                new TinkersRecipeBridge.AlloyReactionRule("molten.alumite", Arrays.asList("molten.aluminium", "molten.iron", "molten.obsidian"))
        );
        assertTrue(TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                rules, Collections.singletonList("molten.copper"), "molten.tin", null),
                "Residual Molten Copper + Molten Tin MUST be blocked for pure-metal melts");
        assertFalse(TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                rules, Collections.singletonList("molten.copper"), "molten.tin", "molten.bronze"),
                "Molten Copper + Molten Tin MUST be allowed when target alloy IS Molten Bronze");
        assertTrue(TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                Collections.singletonList("molten.cobalt"), "molten.ardite", null),
                "Cobalt + Ardite pure casts must detect unwanted Manyullyn formation");
        assertFalse(TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                rules, Collections.singletonList("molten.iron"), "molten.aluminium", null),
                "2 of 3 Alumite inputs (Iron + Aluminium without Obsidian) do NOT react");
        assertTrue(TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                rules, Arrays.asList("molten.iron", "molten.obsidian"), "molten.aluminium", null),
                "All 3 Alumite inputs in tank DO react into Alumite");

        // 2. 严禁在浇筑金属铸模时把昂贵的钴/玛玉灵工具部件当成耗材烧毁！
        IngredientSpec castSpec = TinkersRecipeBridge.buildSafeConsumedPartCastSpec(
                "TConstruct:pickaxeHead", "Pickaxe Head", 1, Arrays.asList(3, 5, 1));
        assertFalse(castSpec.alternatives.isEmpty());
        assertEquals(1, castSpec.alternatives.get(0).meta, "Stone (meta=1) must rank #1 when craftable in Part Builder");
        assertEquals(3, castSpec.alternatives.get(1).meta, "Flint (meta=3) must rank #2 ahead of Bone (meta=5)");
        for (ItemKey alt : castSpec.alternatives) {
            assertNotEquals(ItemKey.WILDCARD_META, alt.meta, "Consumed tool-part cast spec MUST NEVER use WILDCARD_META!");
            assertTrue(TinkersRecipeBridge.isSafeCastTemplateMaterialId(alt.meta),
                    "Unexpected unsafe template meta: " + alt.meta);
        }
        assertFalse(castSpec.accepts(ItemKey.of("TConstruct:pickaxeHead", 10, "Cobalt Pickaxe Head")),
                "Cobalt Pickaxe Head (meta=10) must NEVER be accepted/incinerated for making a Cast!");
        assertFalse(castSpec.accepts(ItemKey.of("TConstruct:pickaxeHead", 12, "Manyullyn Pickaxe Head")),
                "Manyullyn Pickaxe Head (meta=12) must NEVER be accepted/incinerated for making a Cast!");
        assertFalse(castSpec.accepts(ItemKey.of("TConstruct:pickaxeHead", 16, "Steel Pickaxe Head")),
                "Steel Pickaxe Head (meta=16) must NEVER be accepted/incinerated for making a Cast!");
        assertTrue(castSpec.accepts(ItemKey.of("TConstruct:pickaxeHead", 1, "Stone Pickaxe Head")));
        assertTrue(castSpec.accepts(ItemKey.of("TConstruct:pickaxeHead", 6, "Netherrack Pickaxe Head")));

        // 3. 匠魂箭杆特殊材质分类器与自定义附属材质兜底识别
        assertEquals(TinkersRecipeBridge.SpecialPartKind.ARROW_SHAFT,
                TinkersRecipeBridge.classifySpecialPartName("TConstruct:arrowShaft", "ArrowShaftItem"));
        assertEquals("ArrowShaftMaterial",
                TinkersRecipeBridge.customMaterialClassToken(TinkersRecipeBridge.SpecialPartKind.ARROW_SHAFT));
        List<TinkersRecipeBridge.MaterialSpec> shaftMats =
                TinkersRecipeBridge.getFallbackSpecialPartMaterials(TinkersRecipeBridge.SpecialPartKind.ARROW_SHAFT);
        assertEquals(4, shaftMats.size());
        assertEquals(0, shaftMats.get(0).id); // 木质箭杆
        assertEquals(1, shaftMats.get(1).id); // 骨质箭杆
        assertEquals(2, shaftMats.get(2).id); // 芦苇/甘蔗箭杆
        assertEquals(3, shaftMats.get(3).id); // 烈焰棒箭杆

        // 4. 安全的非残缺快照构建器：索引中途抛出异常时干净返回 null，绝不暴露半成品缓存
        String failedSnap = TinkersRecipeBridge.buildSnapshotOrNullOnError(() -> {
            throw new IllegalStateException("Simulated mid-indexing failure");
        });
        assertNull(failedSnap, "Throwing mid-indexing must return null rather than publishing a partial snapshot");
        assertEquals("ok", TinkersRecipeBridge.buildSnapshotOrNullOnError(() -> "ok"));
    }

    @Test
    void productionLinePolicyAndVirtualMachineShadowOverclockAndPartialFeedAccounting() {
        // 1. 无线 AE2 端口守卫与黑盒产线基准库存下限截断
        assertTrue(ProductionLineRecipeBridge.LineExecutionPolicy.isWirelessAe2Port(WorldStation.AE2_WIRELESS_POS));
        assertFalse(ProductionLineRecipeBridge.LineExecutionPolicy.isWirelessAe2Port(new BlockPos3(10, 64, 10)));
        assertEquals(12, ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                ProductionLine.Mode.BLACK_BOX, 20, 62, 50),
                "BLACK_BOX must only harvest newly produced items above baseline (62 - 50 = 12)");
        assertEquals(20, ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                ProductionLine.Mode.PASSIVE, 20, 62, 50),
                "PASSIVE mode may harvest directly from accumulated stock");

        // 2. 部分投料时的影子批次记账（防止某个输入口塞满后虚增幽灵待产批次！）
        ItemKey copper = ItemKey.of("gregtech:gt.metaitem.01", 11035, "Copper Ingot");
        ItemKey tin = ItemKey.of("gregtech:gt.metaitem.01", 11057, "Tin Ingot");
        Map<ItemKey, Integer> totalIn = new LinkedHashMap<>();
        totalIn.put(copper, 30); // 每批 3 个 * 10 批 = 需 30 个铜
        totalIn.put(tin, 10);    // 每批 1 个 * 10 批 = 需 10 个锡
        Map<ItemKey, Integer> remItems = new LinkedHashMap<>();
        remItems.put(copper, 6); // 实际塞入 24 个铜 -> 仅够支撑 8 批铜
        remItems.put(tin, 4);    // 实际塞入 6 个锡 -> 仅够支撑 6 批锡（木桶短板限制有效批次为 6）
        assertEquals(6, ProductionLineRecipeBridge.LineExecutionPolicy.computeFullyFedBatches(
                10, totalIn, remItems, Collections.emptyMap()),
                "Only 6 complete recipe batches have 100% of their inputs fed");

        // 3. 兼容产线 ID 中含冒号及被动产线键名的 extractLineRecipeId 提取逻辑
        assertEquals("poly_chain", ProductionLineRecipeBridge.extractLineRecipeId(
                "blackbox:chem:line_1:poly_chain:gregtech:gt.metaitem.01@17874", "chem:line_1"));
        assertEquals("passive:fluid:oxygen", ProductionLineRecipeBridge.extractLineRecipeId(
                "passive:air_sep:1:fluid:oxygen", "air_sep:1"));

        // 4. VirtualMachineShadow 中 ULV->LV 不折半保持 1 倍耗时、高于 LV（tier > 1）每级耗时折半的超频计算
        assertEquals(32, VirtualMachineShadow.computeOverclockedDuration(32, 0, 1),
                "ULV (tier 0) recipe on LV (tier 1) machine runs at 1x (32t), NOT halved!");
        assertEquals(16, VirtualMachineShadow.computeOverclockedDuration(32, 0, 2),
                "ULV (tier 0) recipe on MV (tier 2) machine overclocks once to 16t");
        assertEquals(8, VirtualMachineShadow.computeOverclockedDuration(32, 1, 3),
                "LV (tier 1) recipe on HV (tier 3) machine overclocks twice to 8t");

        VirtualMachineShadow shadow = new VirtualMachineShadow("proxy-1", new BlockPos3(5, 64, 5));
        ItemKey bronze = ItemKey.of("gregtech:gt.metaitem.01", 11300, "Bronze Ingot");
        shadow.enqueueFedWork(bronze, 4, Collections.emptyList(), 20, 2);
        assertNotNull(shadow.peekHeadBatch());
        assertEquals(bronze, shadow.peekHeadBatch().primaryOutput);
        for (int t = 0; t < 20; t++) shadow.tick(true);
        assertEquals(4, shadow.getPredictedOutputCount(bronze));
        shadow.recordHarvested(bronze, 3);
        assertEquals(1, shadow.getPredictedOutputCount(bronze));
    }

    @Test
    void productionQueuePerEntryPinIsolationAndCumulativeBaseResourceDeduction() {
        ProductionQueue q = ProductionQueue.get();
        q.clear();
        try {
            ItemKey plate = ItemKey.of("gregtech:gt.metaitem.01", 17032, "Iron Plate");
            ItemKey ingot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
            ItemKey hammer = ItemKey.of("gregtech:gt.metatool.01", 12, "Hammer");

            int idxBender = q.addNewEntryWithPinnedRecipe(plate, null, 4, "gt.recipe.metalbender");
            int idxHammer = q.addNewEntryWithPinnedRecipe(plate, null, 2, "vanilla:crafting_table");
            assertEquals(2, q.size());

            ProductionQueue.QueueEntry e0 = q.getEntries().get(idxBender);
            ProductionQueue.QueueEntry e1 = q.getEntries().get(idxHammer);
            assertEquals("gt.recipe.metalbender", q.getEffectivePinnedRecipes(e0).get(plate.canonicalKey()));
            assertEquals("vanilla:crafting_table", q.getEffectivePinnedRecipes(e1).get(plate.canonicalKey()));

            RecipeStep benderStep = new RecipeStep(
                    "gt:bender:iron_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.metalbender",
                    1, 1, 40,
                    Arrays.asList(IngredientSpec.circuit(1),
                            IngredientSpec.consumed(ingot, 1)),
                    Collections.emptyList(), false, plate, 1, Collections.emptyList());
            RecipeStep craftStep = new RecipeStep(
                    "craft:iron_plate", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                    0, -1, 10,
                    Arrays.asList(IngredientSpec.nonConsumedCatalyst(hammer), IngredientSpec.consumed(ingot, 2)),
                    Collections.emptyList(), true, plate, 1, Collections.emptyList());

            IRecipeSource fakeSource = target -> plate.matches(target)
                    ? Arrays.asList(benderStep, craftStep)
                    : Collections.emptyList();

            WorldStation bender = WorldStation.gtMachine(new BlockPos3(10, 64, 10), "gt.recipe.metalbender", "LV Bender", 1, 200, 1);
            WorldStation table = new WorldStation(new BlockPos3(12, 64, 10), StationType.CRAFTING_STATION,
                    "vanilla:crafting_table", "Crafting Table", 0, -1, -1);

            // 1) 拥有 8 个铁锭时（4 个供卷板机 + 4 个供锻造锤）：任务 0 规划卷板机，任务 1 扣减预留库存后自动改走工作台锤板！
            Map<ItemKey, Integer> stock8 = new LinkedHashMap<>();
            stock8.put(ingot, 8);
            stock8.put(hammer, 1);
            q.replanAll(stock8, Arrays.asList(bender, table), fakeSource, null);
            assertTrue(e0.getLastPlan().success);
            assertTrue(e1.getLastPlan().success);
            assertEquals("gt.recipe.metalbender", e0.getLastPlan().stages.get(0).recipe.machineId,
                    "Entry 0 must honor its per-entry Bender pin");
            assertEquals("vanilla:crafting_table", e1.getLastPlan().stages.get(0).recipe.machineId,
                    "Entry 1 must honor its distinct per-entry Crafting Table pin on the same target ItemKey");

            // 2) 仅有 5 个铁锭时：任务 0 预占 4 个铁锭 -> 仅剩 1 个铁锭，任务 1（至少需 2 个）必须如实宣告缺料失败！
            Map<ItemKey, Integer> stock5 = new LinkedHashMap<>();
            stock5.put(ingot, 5);
            stock5.put(hammer, 1);
            q.replanAll(stock5, Arrays.asList(bender, table), fakeSource, null);
            assertNotNull(e0.getLastPlan());
            assertTrue(e0.getLastPlan().success, "Entry 0 (4 ingots via Bender) must succeed");
            assertNotNull(e1.getLastPlan());
            assertFalse(e1.getLastPlan().success,
                    "Entry 1 must NOT double-spend the 4 Iron Ingots already reserved by Entry 0!");
        } finally {
            q.clear();
        }
    }

    @Test
    void productionJobSmelteryGuardSlotMathCollectChainingAndNextTargetHints() {
        // 1. 未收齐产物的 Mode.FULL 升级重试，以及将不消耗催化剂槽位数计入 minFreeForCollect 背包预留空间
        WorldStation bender = WorldStation.gtMachine(new BlockPos3(20, 64, 20), "gt.recipe.metalbender", "LV Bender", 1, 200, 1);
        ItemKey plate = ItemKey.of("gregtech:gt.metaitem.01", 17032, "Iron Plate");
        ItemKey ingot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        RecipeStep step = new RecipeStep("r1", RecipeStep.Kind.GT_MACHINE, "gt.recipe.metalbender",
                1, 1, 40, Collections.singletonList(IngredientSpec.consumed(ingot, 1)),
                Collections.emptyList(), false, plate, 1, Collections.emptyList());
        ProductionPlan.PlannedStage st = new ProductionPlan.PlannedStage(
                0, step, bender, 8, 8, Collections.singletonMap(ingot, 8), Collections.emptyList());
        ActiveMachineRun incompleteRun = new ActiveMachineRun(st, bender, 0L);
        incompleteRun.collectedOutput = 4; // 8 个预期产物中仅收回了 4 个！
        assertTrue(ProductionJob.shouldPromoteIncompleteInlineMachineRun(incompleteRun),
                "Incomplete Mode.FULL run (4/8) MUST be promoted to runningStages instead of marked complete");
        incompleteRun.collectedOutput = 8;
        assertFalse(ProductionJob.shouldPromoteIncompleteInlineMachineRun(incompleteRun));

        assertEquals(4, ProductionJob.computeMinFreeSlotsForCollect(0, 0));
        assertEquals(6, ProductionJob.computeMinFreeSlotsForCollect(0, 2),
                "Must reserve extra free inventory slots for retrieving 2 loaded non-consumed molds/catalysts");
        assertEquals(7, ProductionJob.computeMinFreeSlotsForCollect(3, 2));

        // 2. 炼药锅洗粉水位消耗计算 ((batches + 63) / 64) 及不可堆叠水桶装水动作的空槽预留
        assertEquals(1, ProductionJob.computeNeededCauldronWaterLevels(1));
        assertEquals(1, ProductionJob.computeNeededCauldronWaterLevels(4));
        assertEquals(1, ProductionJob.computeNeededCauldronWaterLevels(64));
        assertEquals(2, ProductionJob.computeNeededCauldronWaterLevels(65));
        assertEquals(3, ProductionJob.computeNeededCauldronWaterLevels(192));
        assertEquals(4, ProductionJob.computeNeededCauldronWaterLevels(193));

        WorldStation waterSrc = WorldStation.waterSource(new BlockPos3(0, 64, 0));
        ItemKey emptyBucket = ItemKey.of("minecraft:bucket", 0, "Bucket");
        ItemKey waterBucket = ItemKey.of("minecraft:water_bucket", 0, "Water Bucket");
        RecipeStep wfStep = new RecipeStep("wf:bucket", RecipeStep.Kind.WATER_FILL, "gtnhrts:water_source",
                0, -1, 10, Collections.singletonList(IngredientSpec.consumed(emptyBucket, 1)),
                Collections.emptyList(), false, waterBucket, 1, Collections.emptyList());
        ProductionPlan.PlannedStage wfStage = new ProductionPlan.PlannedStage(
                0, wfStep, waterSrc, 8, 8, Collections.singletonMap(emptyBucket, 8), Collections.emptyList());
        assertEquals(9, ProductionJob.computeMinFreeSlotsForPendingStage(wfStage, 0),
                "8x unstackable water_bucket WATER_FILL must reserve 9 free slots (8 outputs + 1 margin)");

        // 3. 冶炼炉防串味熔炼守卫：拦截钴+阿迪特纯金属铸件混熔，放行铜+锡 -> 青铜的目标合金混熔！
        BlockPos3 smPos = new BlockPos3(30, 64, 30);
        WorldStation smeltery = WorldStation.ticSmeltery(smPos);
        WorldStation castTbl = WorldStation.ticCastingTable(new BlockPos3(31, 64, 30), smPos, new BlockPos3(31, 65, 30));
        ItemKey moltenCu = ItemKey.smelteryFluid("molten.copper", "Molten Copper");
        ItemKey moltenSn = ItemKey.smelteryFluid("molten.tin", "Molten Tin");
        ItemKey moltenBronze = ItemKey.smelteryFluid("molten.bronze", "Molten Bronze");
        ItemKey bronzeHead = ItemKey.of("TConstruct:pickaxeHead", 13, "Bronze Pickaxe Head");

        RecipeStep meltCuRec = new RecipeStep("m_cu", RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery",
                0, -1, 80, Collections.singletonList(IngredientSpec.consumed(ItemKey.of("cu", 0, "Cu"), 1)),
                Collections.emptyList(), false, moltenCu, 144, Collections.emptyList());
        RecipeStep meltSnRec = new RecipeStep("m_sn", RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery",
                0, -1, 80, Collections.singletonList(IngredientSpec.consumed(ItemKey.of("sn", 0, "Sn"), 1)),
                Collections.emptyList(), false, moltenSn, 144, Collections.emptyList());
        RecipeStep alloyBrRec = new RecipeStep("a_br", RecipeStep.Kind.TIC_SMELTERY_ALLOY, "tconstruct:smeltery",
                0, -1, 10, Arrays.asList(IngredientSpec.consumed(moltenCu, 432), IngredientSpec.consumed(moltenSn, 144)),
                Collections.emptyList(), false, moltenBronze, 576, Collections.emptyList());
        RecipeStep castHeadRec = new RecipeStep("c_hd", RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table",
                0, -1, 40, Collections.singletonList(IngredientSpec.consumed(moltenCu, 144)),
                Collections.emptyList(), false, bronzeHead, 1, Collections.emptyList());

        Set<Integer> deps01 = new LinkedHashSet<>(Arrays.asList(0, 1));
        ProductionPlan.PlannedStage sMeltCu = new ProductionPlan.PlannedStage(
                0, meltCuRec, smeltery, 3, 432, Collections.emptyMap(), Collections.emptyList());
        ProductionPlan.PlannedStage sMeltSn = new ProductionPlan.PlannedStage(
                1, meltSnRec, smeltery, 1, 144, Collections.emptyMap(), Collections.emptyList());
        ProductionPlan.PlannedStage sAlloyBr = new ProductionPlan.PlannedStage(
                2, alloyBrRec, smeltery, 1, 576, Collections.emptyMap(), Collections.emptyList(), deps01);
        ProductionPlan alloyPlan = ProductionPlan.ok(moltenBronze, 576,
                Arrays.asList(sMeltCu, sMeltSn, sAlloyBr), Collections.emptyMap(), Collections.emptyMap(), null);

        String cuAllowed = ProductionJob.SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(alloyPlan, new boolean[3], sMeltCu);
        String snAllowed = ProductionJob.SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(alloyPlan, new boolean[3], sMeltSn);
        assertEquals("molten.bronze", cuAllowed);
        assertEquals("molten.bronze", snAllowed);
        assertTrue(ProductionJob.SmelteryMeltGuardPolicy.canCoBatchMeltStage(
                Collections.singletonList("molten.copper"),
                Collections.singletonList("molten.copper"),
                Collections.singletonList(cuAllowed),
                "molten.tin", snAllowed),
                "Copper + Tin both feeding TIC_SMELTERY_ALLOY Bronze MUST be co-batched");

        // 当铜锭用于纯铜浇筑台阶段时，allowedAlloy 为 null -> 绝不能与锡锭同炉混烧变成青铜！
        ProductionPlan.PlannedStage sPureCast = new ProductionPlan.PlannedStage(
                2, castHeadRec, castTbl, 1, 1, Collections.emptyMap(), Collections.emptyList(), Collections.singleton(0));
        ProductionPlan purePlan = ProductionPlan.ok(bronzeHead, 1,
                Arrays.asList(sMeltCu, sMeltSn, sPureCast), Collections.emptyMap(), Collections.emptyMap(), null);
        assertNull(ProductionJob.SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(purePlan, new boolean[3], sMeltCu));
        assertFalse(ProductionJob.SmelteryMeltGuardPolicy.canCoBatchMeltStage(
                Collections.singletonList("molten.copper"),
                Collections.singletonList("molten.copper"),
                Collections.singletonList(null),
                "molten.tin", snAllowed),
                "Pure-cast Copper MUST NOT co-batch with Tin");

        // 4. 顺路连收产物与产线输出口收取距离判定 + ActiveMachineRun 超过 64 个固体产物的满槽检查
        assertTrue(ProductionJob.TravelAwareDispatchPolicy.shouldChainReadyCollectBeforePending(true, 9.5D, 15.0D));
        assertTrue(ProductionJob.TravelAwareDispatchPolicy.shouldChainReadyCollectBeforePending(true, 14.0D, 35.0D));
        assertFalse(ProductionJob.TravelAwareDispatchPolicy.shouldChainReadyCollectBeforePending(true, 14.0D, 22.0D));
        assertFalse(ProductionJob.TravelAwareDispatchPolicy.shouldChainReadyCollectBeforePending(false, 4.0D, 50.0D));

        BlockPos3 inPortPos = new BlockPos3(100, 64, 100);
        BlockPos3 outPortPos = new BlockPos3(12, 64, 10);
        ProductionLine bbLine = ProductionLine.blackBox(
                "bb1", "Ore Line", null,
                Collections.singletonList(ProductionLine.PortBinding.generic(inPortPos, ProductionLine.PortRole.INPUT_PORT)),
                Collections.singletonList(ProductionLine.PortBinding.generic(outPortPos, ProductionLine.PortRole.OUTPUT_PORT)),
                Collections.singletonList(new ProductionLine.LineRecipe("r0",
                        Collections.singletonList(new RecipeStep.ItemAmount(ingot, 1)),
                        Collections.singletonList(new RecipeStep.ItemAmount(plate, 1)))));
        ActiveMachineRun lineRun = new ActiveMachineRun(st, WorldStation.productionLine(bbLine), 0L);
        lineRun.boundLine = bbLine;
        assertEquals(outPortPos, ProductionJob.resolveCollectTargetPos(lineRun),
                "ProductionLine collect target MUST be outputPorts[0], NOT inputPorts[0]!");
        assertEquals(2.0D, ProductionJob.computeCollectDistanceBlocks(lineRun, new BlockPos3(10, 64, 10)), 1.0E-6D);

        ProductionLineAction collectPla = new ProductionLineAction(
                lineRun, bbLine, ProductionLineAction.Mode.COLLECT_OR_TOPUP)
                .withNextTargetHint(new BlockPos3(25, 64, 25));
        assertEquals(outPortPos, collectPla.getCurrentHighlightPos());
        assertEquals(new BlockPos3(25, 64, 25), collectPla.getNextTargetHint());

        // 5. 验证取料（含抽屉偏好）、存物归仓、工作站合成、机器加工、
        //    匠魂工具台合成与匠魂冶炼炉动作的下一站坐标提示（withNextTargetHint）传递
        BlockPos3 hint = new BlockPos3(40, 64, 15);
        StorageFetchAction sfa = new StorageFetchAction(new BlockPos3(10, 64, 10), Collections.singletonMap(ingot, 4))
                .withNextTargetHint(hint);
        assertEquals(hint, sfa.getNextTargetHint());
        assertEquals(1, StorageFetchAction.computeDrawerApproachRadius(hint));
        assertEquals(2, StorageFetchAction.computeDrawerApproachRadius(null));
        BlockPos3 biasedDrawerStand = StorageFetchAction.biasDrawerStandGoal(
                new BlockPos3(10, 64, 11), new BlockPos3(10, 64, 10), 0, 1, hint);
        assertEquals(new BlockPos3(11, 64, 12), biasedDrawerStand,
                "Drawer stand goal must bias laterally/outward toward nextTargetHint while staying inside drawer reach");

        StorageDepositAction sda = new StorageDepositAction(new BlockPos3(10, 64, 10), Collections.emptySet(), 8)
                .withNextTargetHint(hint);
        assertEquals(hint, sda.getNextTargetHint());

        WorldStation bench = new WorldStation(new BlockPos3(15, 64, 15), StationType.CRAFTING_STATION,
                "vanilla:crafting_table", "Bench", 0, -1, -1);
        ProductionPlan.PlannedStage craftStage = new ProductionPlan.PlannedStage(
                0, step, bench, 1, 1, Collections.emptyMap(), Collections.emptyList());
        CraftStationAction csa = new CraftStationAction(craftStage).withNextTargetHint(hint);
        assertEquals(hint, csa.getNextTargetHint());

        MachineProcessAction mpa = new MachineProcessAction(
                incompleteRun, MachineProcessAction.Mode.LOAD_ONLY, true, Collections.emptyMap())
                .withNextTargetHint(hint);
        assertEquals(hint, mpa.getNextTargetHint());

        ProductionPlan.PlannedStage ticStage = new ProductionPlan.PlannedStage(
                0, step, WorldStation.ticPartBuilder(new BlockPos3(16, 64, 15)), 1, 1,
                Collections.emptyMap(), Collections.emptyList());
        TinkersCraftAction tca = new TinkersCraftAction(ticStage).withNextTargetHint(hint);
        assertEquals(hint, tca.getNextTargetHint());

        TinkersSmelteryAction tsa = TinkersSmelteryAction.createParallelMeltLoader(
                sMeltCu, Collections.singletonList(new TinkersSmelteryAction.MeltLoadSpec(sMeltCu, 0, "molten.bronze")))
                .withNextTargetHint(hint);
        assertEquals(hint, tsa.getNextTargetHint());

        // 6. ActiveMachineRun 单方块机器在总产量 >64 时的输出槽塞满提前收取判定
        assertFalse(ActiveMachineRun.shouldVisitForSolidOutputSlot(64, 128, 128, 20L), "Must wait >=40 ticks since last visit");
        assertTrue(ActiveMachineRun.shouldVisitForSolidOutputSlot(64, 128, 128, 40L),
                "100%-chance >64 solid singleblock must visit once 64 items fill the output stack");
        assertTrue(ActiveMachineRun.shouldVisitForSolidOutputSlot(12, 12, 12, 40L),
                "Must visit immediately once output slot holds >= neededRem");
    }

    @Test
    void chestIndexMultiItemFindItQueriesAllMissingNonFluidHintsBeforeBlindSweep() {
        ItemKey fluidOxygen = ItemKey.fluid("oxygen", "Oxygen");
        ItemKey moltenTin = ItemKey.smelteryFluid("molten.tin", "Molten Tin");
        ItemKey copper = ItemKey.of("gregtech:gt.metaitem.01", 11035, "Copper Ingot");
        ItemKey rubber = ItemKey.of("gregtech:gt.metaitem.01", 17880, "Rubber Sheet");
        ItemKey redAlloy = ItemKey.of("gregtech:gt.metaitem.01", 11308, "Red Alloy Ingot");

        List<ItemKey> hints = Arrays.asList(fluidOxygen, copper, moltenTin, rubber, redAlloy);
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();

        // 第 1 轮扫描：跳过索引 0（流体） -> 选中索引 1（铜锭）触发高亮寻物
        int idx1 = ChestIndexAction.MultiItemFindItPolicy.selectNextMissingHintIndex(hints, 0, stock);
        assertEquals(1, idx1);

        // 假设为找铜锭打开的高亮箱子 A 里恰好顺带发现了缺失的橡胶！
        stock.put(copper, 16);
        stock.put(rubber, 32);

        // 第 2 轮从 idx1 + 1 (= 2) 继续：跳过索引 2（冶炼炉流体）及索引 3（橡胶已入库！） -> 选中索引 4（红石合金）
        int idx2 = ChestIndexAction.MultiItemFindItPolicy.selectNextMissingHintIndex(hints, idx1 + 1, stock);
        assertEquals(4, idx2);

        // 第 3 轮从 idx2 + 1 (= 5) 继续：所有缺失的非流体物品均已查询完毕 -> 返回 -1 结束
        int idx3 = ChestIndexAction.MultiItemFindItPolicy.selectNextMissingHintIndex(hints, idx2 + 1, stock);
        assertEquals(-1, idx3);

        // FindItBridge 的通配 meta 截断与查询冷却辅助方法校验
        assertEquals(0, FindItBridge.normalizeFindItMeta(Short.MAX_VALUE));
        assertEquals(0, FindItBridge.normalizeFindItMeta(-1));
        assertEquals(14, FindItBridge.normalizeFindItMeta(14));
        assertTrue(FindItBridge.isOnCooldown(1000L, 1400L));
        assertFalse(FindItBridge.isOnCooldown(1000L, 1700L));
    }
}
