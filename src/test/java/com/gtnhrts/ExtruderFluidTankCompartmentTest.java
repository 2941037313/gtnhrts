package com.gtnhrts;

import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 覆盖以下特性的回归测试套件：
 * 1. 压模机（{@code gt.recipe.extruder}）在制作金属杆与长杆时严格优先于车床及工作台锉刀配方。
 * 2. 流体提取机（{@code gt.recipe.fluidextractor}）+ 流体固化机（{@code gt.recipe.fluidsolidifier}）自动合成链路，
 *    包含橡胶/聚合物锭与矿浆原料准入规则，同时确保化学合成路线优先级高于回炉重熔。
 * 3. 铁路模组集水器（{@code 集水器}）、EnderIO 蓄水池（{@code 蓄水池}）及水槽的空桶直接舀水判定。
 * 4. Binnie Core 组合箱（{@code 组合箱}）异步 GUI 槽位注册等待机制与原版大箱子两半去重。
 */
class ExtruderFluidTankCompartmentTest {

    private static final class SimpleRecipeSource implements IRecipeSource {
        private final Map<String, List<RecipeStep>> byOutput = new LinkedHashMap<>();

        void add(RecipeStep step) {
            byOutput.computeIfAbsent(step.primaryOutput.canonicalKey(), k -> new ArrayList<>()).add(step);
        }

        @Override
        public List<RecipeStep> findRecipesProducing(ItemKey target) {
            List<RecipeStep> out = byOutput.get(target.canonicalKey());
            return out != null ? out : Collections.emptyList();
        }
    }

    @Test
    void extruderStrictlyPreferredOverLatheAndFileForRodsAndLongRods() {
        SimpleRecipeSource recipes = new SimpleRecipeSource();
        ItemKey steelIngot = new ItemKey("gregtech:gt.metaitem.01", 11305, "钢锭",
                Collections.singleton("ingotSteel"));
        ItemKey steelRod = new ItemKey("gregtech:gt.metaitem.01", 23305, "钢杆",
                Collections.singleton("stickSteel"));
        ItemKey longSteelRod = new ItemKey("gregtech:gt.metaitem.01", 22305, "长钢杆",
                Collections.singleton("stickLongSteel"));
        ItemKey smallSteelDust = new ItemKey("gregtech:gt.metaitem.01", 1305, "小堆钢粉",
                Collections.singleton("dustSmallSteel"));
        ItemKey shapeRod = ItemKey.of("gregtech:gt.metaitem.01", 32352, "压模模具（杆）");
        ItemKey shapeLongRod = ItemKey.of("gregtech:gt.metaitem.01", 32364, "压模模具（长杆）");
        ItemKey gtFile = new ItemKey("gregtech:gt.metatool.01", 18, "锉刀",
                Collections.singleton("craftingToolFile"));

        assertTrue(ProductionPlanner.RodPriorityPolicy.isRodTypeTarget(steelRod));
        assertTrue(ProductionPlanner.RodPriorityPolicy.isRodTypeTarget(longSteelRod));
        assertFalse(ProductionPlanner.RodPriorityPolicy.isRodTypeTarget(shapeRod),
                "Extruder Shape (Rod) must NOT be misclassified as a rod target");
        assertFalse(ProductionPlanner.RodPriorityPolicy.isRodTypeTarget(
                new ItemKey("minecraft:stick", 0, "木棍", Collections.singleton("stickWood"))),
                "Wooden sticks must NOT trigger metal Extruder bias");

        // 1. 工作台配锉刀：1x 钢锭 -> 1x 钢杆
        recipes.add(new RecipeStep(
                "craft:file_steel_rod", RecipeStep.Kind.CRAFTING_3X3, "minecraft:crafting_table",
                0, -1, 10,
                Arrays.asList(IngredientSpec.tool(Collections.singletonList(gtFile), "File"),
                        IngredientSpec.consumed(steelIngot, 1)),
                null, true, steelRod, 1, null));

        // 2. LV 车床：1x 钢锭 -> 1x 钢杆 + 2x 小撮钢粉（无需模具，机器等级更低！）
        recipes.add(new RecipeStep(
                "gt:lathe:steel_rod", RecipeStep.Kind.GT_MACHINE, "gt.recipe.lathe",
                1, -1, 80,
                Collections.singletonList(IngredientSpec.consumed(steelIngot, 1)),
                null, false, steelRod, 1,
                Collections.singletonList(new RecipeStep.ItemAmount(smallSteelDust, 2))));

        // 3. MV 压模机：1x 钢锭 + 不消耗压模模具(杆) -> 2x 钢杆
        recipes.add(new RecipeStep(
                "gt:extruder:steel_rod", RecipeStep.Kind.GT_MACHINE, "gt.recipe.extruder",
                2, -1, 112,
                Arrays.asList(IngredientSpec.consumed(steelIngot, 1),
                        IngredientSpec.nonConsumedCatalyst(shapeRod)),
                null, false, steelRod, 2, null));

        // 4. 长金属杆：锻造锤（2x 钢杆 -> 1x 长钢杆）对比压模机（1x 钢锭 + 模具 -> 1x 长钢杆）
        recipes.add(new RecipeStep(
                "gt:hammer:long_steel_rod", RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer",
                1, -1, 60,
                Collections.singletonList(IngredientSpec.consumed(steelRod, 2)),
                null, false, longSteelRod, 1, null));
        recipes.add(new RecipeStep(
                "gt:extruder:long_steel_rod", RecipeStep.Kind.GT_MACHINE, "gt.recipe.extruder",
                2, -1, 112,
                Arrays.asList(IngredientSpec.consumed(steelIngot, 1),
                        IngredientSpec.nonConsumedCatalyst(shapeLongRod)),
                null, false, longSteelRod, 1, null));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(steelIngot, 4);
        stock.put(shapeRod, 1);
        stock.put(shapeLongRod, 1);
        stock.put(gtFile, 1);

        List<WorldStation> allStations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(1, 64, 0), "Crafting Table"),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.lathe", "LV Lathe", 1, 1, -1),
                WorldStation.gtMachine(new BlockPos3(3, 64, 0), "gt.recipe.hammer", "LV Forge Hammer", 1, 1, -1),
                WorldStation.gtMachine(new BlockPos3(4, 64, 0), "gt.recipe.extruder", "MV Extruder", 2, 2, -1)
        );

        ProductionPlan rodPlan = ProductionPlanner.plan(steelRod, 4, stock, allStations, recipes);
        assertTrue(rodPlan.success, () -> "Rod plan must succeed: " + rodPlan.missing);
        assertEquals(1, rodPlan.stages.size());
        assertEquals("gt.recipe.extruder", rodPlan.stages.get(0).recipe.machineId,
                "Extruder must win over LV Lathe and File for Steel Rod even with tight stock=4");
        assertEquals(2, rodPlan.stages.get(0).batches, "4 rods in Extruder should only consume 2 Steel Ingots");

        ProductionPlan longRodPlan = ProductionPlanner.plan(longSteelRod, 2, stock, allStations, recipes);
        assertTrue(longRodPlan.success);
        assertEquals(1, longRodPlan.stages.size());
        assertEquals("gt.recipe.extruder", longRodPlan.stages.get(0).recipe.machineId,
                "Extruder must win for Long Steel Rod");

        // 降级兜底检查：未放置压模机时，车床路线依然能正常规划完成！
        List<WorldStation> lvOnlyStations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(1, 64, 0), "Crafting Table"),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.lathe", "LV Lathe", 1, 1, -1)
        );
        ProductionPlan fallbackPlan = ProductionPlanner.plan(steelRod, 2, stock, lvOnlyStations, recipes);
        assertTrue(fallbackPlan.success);
        assertEquals("gt.recipe.lathe", fallbackPlan.stages.get(0).recipe.machineId,
                "When Extruder is absent, planner must fall back cleanly to Lathe");
    }

    @Test
    void fluidExtractorAndFluidSolidifierChainRubberBarToRubberRingWhileKeepingChemPriority() {
        // 1. 验证聚合物熔融原料分类器允许使用干净的锭/棒与粉末，同时拦截板材/环/方块成品
        assertTrue(InGameRecipeSource.isPolymerOrRubberFluidName("molten.rubber"));
        assertTrue(InGameRecipeSource.isPolymerOrRubberFluidName("molten.plastic"));
        assertTrue(InGameRecipeSource.isPolymerOrRubberFluidName("molten.silicone"));
        assertTrue(InGameRecipeSource.isCleanPolymerMeltFeedstock("ingot", "ingotRubber ingotAnyRubber"));
        assertTrue(InGameRecipeSource.isCleanPolymerMeltFeedstock("dust", "dustSilicone"));
        assertTrue(InGameRecipeSource.isCleanPolymerMeltFeedstock(null, "ingotPlastic"));
        assertFalse(InGameRecipeSource.isCleanPolymerMeltFeedstock("plate", "plateRubber"));
        assertFalse(InGameRecipeSource.isCleanPolymerMeltFeedstock("ring", "ringRubber"));
        assertFalse(InGameRecipeSource.isCleanPolymerMeltFeedstock("block", "blockPlastic"));

        // 2. 验证端到端规划链路：橡胶条 -> 流体提取机(144L 熔融橡胶) -> 流体固化机(模具:环) -> 橡胶环
        SimpleRecipeSource recipes = new SimpleRecipeSource();
        ItemKey rubberBar = new ItemKey("gregtech:gt.metaitem.01", 11880, "橡胶锭", Collections.singleton("ingotRubber"));
        ItemKey rawRubber = new ItemKey("gregtech:gt.metaitem.01", 2988, "生橡胶粉", Collections.singleton("dustRawRubber"));
        ItemKey sulfur = new ItemKey("gregtech:gt.metaitem.01", 2022, "硫粉", Collections.singleton("dustSulfur"));
        ItemKey moltenRubber = ItemKey.fluid("molten.rubber", "熔融橡胶");
        ItemKey moldRing = ItemKey.of("gregtech:gt.metaitem.01", 32305, "模具（环）");
        ItemKey rubberRing = new ItemKey("gregtech:gt.metaitem.01", 28880, "橡胶环", Collections.singleton("ringRubber"));

        // 流体提取机（isRecycle=true）：1x 橡胶条 -> 144L 熔融橡胶
        recipes.add(new RecipeStep(
                "gt:fext:rubber_bar", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                1, -1, 0, false, true, 10000, 1,
                32, Collections.singletonList(IngredientSpec.consumed(rubberBar, 1)),
                Collections.emptyList(), false, moltenRubber, 144, Collections.emptyList()));

        // 化学反应釜（isRecycle=false）：9x 生橡胶粉 + 1x 硫粉 -> 1296L 熔融橡胶
        recipes.add(new RecipeStep(
                "gt:chem:rubber", RecipeStep.Kind.GT_MACHINE, "gt.recipe.chemicalreactor",
                1, -1, 0, false, false, 10000, 1,
                160, Arrays.asList(IngredientSpec.consumed(rawRubber, 9), IngredientSpec.consumed(sulfur, 1)),
                Collections.emptyList(), false, moltenRubber, 1296, Collections.emptyList()));

        // 流体固化机：固化模具(环) + 144L 熔融橡胶 -> 4x 橡胶环
        recipes.add(new RecipeStep(
                "gt:solid:rubber_ring", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 20,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(moldRing),
                        IngredientSpec.consumed(moltenRubber, 144)),
                null, false, rubberRing, 4, null));

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.fluidextractor", "LV Fluid Extractor", 1, 1, -1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.fluidsolidifier", "LV Fluid Solidifier", 1, 2, -1),
                WorldStation.gtMachine(new BlockPos3(3, 64, 0), "gt.recipe.chemicalreactor", "LV Chemical Reactor", 1, 2, -1)
        );

        // 场景 A：玩家仅有橡胶条 + 环模具 -> 走“流体提取机 -> 流体固化机”路线成功合成！
        Map<ItemKey, Integer> barStock = new LinkedHashMap<>();
        barStock.put(rubberBar, 4);
        barStock.put(moldRing, 1);

        ProductionPlan chainPlan = ProductionPlanner.plan(rubberRing, 8, barStock, stations, recipes);
        assertTrue(chainPlan.success, () -> "Rubber Bar -> Fluid Extractor -> Fluid Solidifier must succeed: " + chainPlan.missing);
        assertEquals(2, chainPlan.stages.size());
        assertEquals("gt.recipe.fluidextractor", chainPlan.stages.get(0).recipe.machineId);
        assertEquals(288, chainPlan.stages.get(0).expectedOutputCount);
        assertEquals("gt.recipe.fluidsolidifier", chainPlan.stages.get(1).recipe.machineId);

        // 场景 B：玩家同时拥有生橡胶粉 + 硫粉（以及现成橡胶条） -> 化学反应釜路线（isRecycle=false）优先于回炉重熔！
        Map<ItemKey, Integer> chemStock = new LinkedHashMap<>(barStock);
        chemStock.put(rawRubber, 18);
        chemStock.put(sulfur, 4);
        ProductionPlan chemPlan = ProductionPlanner.plan(moltenRubber, 1296, chemStock, stations, recipes);
        assertTrue(chemPlan.success);
        assertEquals("gt.recipe.chemicalreactor", chemPlan.stages.get(0).recipe.machineId,
                "Chemical Reactor synthesis (isRecycle=false) must take priority over bar remelting when raw chemicals are stocked");
    }

    @Test
    void waterTankPolicyAndCompartmentAndDoubleChestPoliciesBehaveCorrectly() {
        // 1. 集水器 / 蓄水池的空桶直接交互舀水准入策略
        assertTrue(StationRegistry.WaterTankPolicy.isDirectBucketFillTankBlock("Railcraft:machine.alpha", 14));
        assertFalse(StationRegistry.WaterTankPolicy.isDirectBucketFillTankBlock("Railcraft:machine.alpha", 0),
                "Non-water-tank Railcraft alpha blocks (e.g. World Anchor / Steam Turbine) must not match");
        assertTrue(StationRegistry.WaterTankPolicy.isDirectBucketFillTankBlock("EnderIO:blockReservoir", 0));
        assertTrue(StationRegistry.WaterTankPolicy.isDirectBucketFillTankBlock("cookingforblockheads:sink", 0));
        assertFalse(StationRegistry.WaterTankPolicy.isDirectBucketFillTankBlock("bartworks:BWHeatedWaterPumpBlock", 0));
        assertTrue(StationRegistry.WaterTankPolicy.isWithinVerticalRange(72, 64),
                "Elevated rooftop 3x3x3 Railcraft Water Tank (+8 above feet) must be within scan range");
        assertFalse(StationRegistry.WaterTankPolicy.isWithinVerticalRange(90, 64));

        // 2. Binnie 组合箱异步槽位注册等待策略及通用存储方块名称识别
        assertTrue(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(
                "binnie.core.craftgui.minecraft.ContainerCraftGUI", 0, 0));
        assertTrue(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(
                "binnie.core.craftgui.minecraft.ContainerCraftGUI", 36, 5));
        assertFalse(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(
                "binnie.core.craftgui.minecraft.ContainerCraftGUI", 436, 2),
                "Once Binnie SLOT_REG populates >36 slots (e.g. 400 compartment + 36 player), wait completes");
        assertFalse(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(
                "binnie.core.craftgui.minecraft.ContainerCraftGUI", 0, 20),
                "Timeout cap prevents hanging on non-slot CraftGUI windows");
        assertFalse(HeadlessContainerHelper.AsyncSlotSyncPolicy.shouldWaitForDynamicSlotRegistration(
                "net.minecraft.inventory.ContainerChest", 27, 0));

        assertTrue(StationRegistry.StorageTilePolicy.isGenericStorageClassName("binnie.core.machines.storage.TileCompartment"));
        assertTrue(StationRegistry.StorageTilePolicy.isGenericStorageClassName("forestry.core.tiles.TileNaturalistChest"));
        assertFalse(StationRegistry.StorageTilePolicy.isGenericStorageClassName("com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityFramingTable"));

        // 3. 原版合并大箱子主半格规范化去重的对称性校验
        BlockPos3 halfA = new BlockPos3(10, 64, 10);
        BlockPos3 halfB = new BlockPos3(11, 64, 10);
        assertTrue(StationRegistry.DoubleChestPolicy.isCanonicalHalf(halfA, halfB));
        assertFalse(StationRegistry.DoubleChestPolicy.isCanonicalHalf(halfB, halfA));
    }
}
