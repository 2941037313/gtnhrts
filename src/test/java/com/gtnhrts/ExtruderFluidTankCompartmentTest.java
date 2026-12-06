package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.execution.HeadlessContainerHelper;
import com.gtnhrts.recipe.IRecipeSource;
import com.gtnhrts.recipe.InGameRecipeSource;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionPlanner;
import com.gtnhrts.recipe.RecipeStep;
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
 * Regression suite covering:
 * 1. Extruder ({@code gt.recipe.extruder}) strict priority over Lathe &amp; Crafting Table (File) for Rod &amp; Long Rod items.
 * 2. Fluid Extractor ({@code gt.recipe.fluidextractor}) + Fluid Solidifier ({@code gt.recipe.fluidsolidifier}) auto-crafting
 *    including rubber/polymer bar &amp; pulp feedstock rules while preserving chemical synthesis priority.
 * 3. Direct bucket scooping eligibility for Railcraft Water Tank ({@code 集水器}), EnderIO Reservoir ({@code 蓄水池}), and Sink.
 * 4. Binnie Core Compartment ({@code 组合箱}) async GUI slot-registration wait &amp; Vanilla Double Chest deduplication.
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

        // 1. Crafting Table with File: 1x Steel Ingot -> 1x Steel Rod
        recipes.add(new RecipeStep(
                "craft:file_steel_rod", RecipeStep.Kind.CRAFTING_3X3, "minecraft:crafting_table",
                0, -1, 10,
                Arrays.asList(IngredientSpec.tool(Collections.singletonList(gtFile), "File"),
                        IngredientSpec.consumed(steelIngot, 1)),
                null, true, steelRod, 1, null));

        // 2. LV Lathe: 1x Steel Ingot -> 1x Steel Rod + 2x Small Steel Dust (no shape required, lower tier!)
        recipes.add(new RecipeStep(
                "gt:lathe:steel_rod", RecipeStep.Kind.GT_MACHINE, "gt.recipe.lathe",
                1, -1, 80,
                Collections.singletonList(IngredientSpec.consumed(steelIngot, 1)),
                null, false, steelRod, 1,
                Collections.singletonList(new RecipeStep.ItemAmount(smallSteelDust, 2))));

        // 3. MV Extruder: 1x Steel Ingot + non-consumed Shape (Rod) -> 2x Steel Rod
        recipes.add(new RecipeStep(
                "gt:extruder:steel_rod", RecipeStep.Kind.GT_MACHINE, "gt.recipe.extruder",
                2, -1, 112,
                Arrays.asList(IngredientSpec.consumed(steelIngot, 1),
                        IngredientSpec.nonConsumedCatalyst(shapeRod)),
                null, false, steelRod, 2, null));

        // 4. Long Rod: Forge Hammer (2x Steel Rod -> 1x Long Steel Rod) vs Extruder (1x Steel Ingot + Shape -> 1x Long Steel Rod)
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

        // Fallback check: when no Extruder exists, Lathe still works cleanly!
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
        // 1. Verify polymer melt feedstock classifier allows clean ingots/bars & dusts while blocking sheets/rings/blocks
        assertTrue(InGameRecipeSource.isPolymerOrRubberFluidName("molten.rubber"));
        assertTrue(InGameRecipeSource.isPolymerOrRubberFluidName("molten.plastic"));
        assertTrue(InGameRecipeSource.isPolymerOrRubberFluidName("molten.silicone"));
        assertTrue(InGameRecipeSource.isCleanPolymerMeltFeedstock("ingot", "ingotRubber ingotAnyRubber"));
        assertTrue(InGameRecipeSource.isCleanPolymerMeltFeedstock("dust", "dustSilicone"));
        assertTrue(InGameRecipeSource.isCleanPolymerMeltFeedstock(null, "ingotPlastic"));
        assertFalse(InGameRecipeSource.isCleanPolymerMeltFeedstock("plate", "plateRubber"));
        assertFalse(InGameRecipeSource.isCleanPolymerMeltFeedstock("ring", "ringRubber"));
        assertFalse(InGameRecipeSource.isCleanPolymerMeltFeedstock("block", "blockPlastic"));

        // 2. Verify end-to-end Planner chain: Rubber Bar -> Fluid Extractor (144L Molten Rubber) -> Fluid Solidifier (Mold: Ring) -> Rubber Ring
        SimpleRecipeSource recipes = new SimpleRecipeSource();
        ItemKey rubberBar = new ItemKey("gregtech:gt.metaitem.01", 11880, "橡胶锭", Collections.singleton("ingotRubber"));
        ItemKey rawRubber = new ItemKey("gregtech:gt.metaitem.01", 2988, "生橡胶粉", Collections.singleton("dustRawRubber"));
        ItemKey sulfur = new ItemKey("gregtech:gt.metaitem.01", 2022, "硫粉", Collections.singleton("dustSulfur"));
        ItemKey moltenRubber = ItemKey.fluid("molten.rubber", "熔融橡胶");
        ItemKey moldRing = ItemKey.of("gregtech:gt.metaitem.01", 32305, "模具（环）");
        ItemKey rubberRing = new ItemKey("gregtech:gt.metaitem.01", 28880, "橡胶环", Collections.singleton("ringRubber"));

        // Fluid Extractor (isRecycle=true): 1x Rubber Bar -> 144L Molten Rubber
        recipes.add(new RecipeStep(
                "gt:fext:rubber_bar", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                1, -1, 0, false, true, 10000, 1,
                32, Collections.singletonList(IngredientSpec.consumed(rubberBar, 1)),
                Collections.emptyList(), false, moltenRubber, 144, Collections.emptyList()));

        // Chemical Reactor (isRecycle=false): 9x Raw Rubber + 1x Sulfur -> 1296L Molten Rubber
        recipes.add(new RecipeStep(
                "gt:chem:rubber", RecipeStep.Kind.GT_MACHINE, "gt.recipe.chemicalreactor",
                1, -1, 0, false, false, 10000, 1,
                160, Arrays.asList(IngredientSpec.consumed(rawRubber, 9), IngredientSpec.consumed(sulfur, 1)),
                Collections.emptyList(), false, moltenRubber, 1296, Collections.emptyList()));

        // Fluid Solidifier: Mold (Ring) + 144L Molten Rubber -> 4x Rubber Ring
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

        // Case A: Player only has Rubber Bars + Mold (Ring) -> Fluid Extractor -> Fluid Solidifier succeeds!
        Map<ItemKey, Integer> barStock = new LinkedHashMap<>();
        barStock.put(rubberBar, 4);
        barStock.put(moldRing, 1);

        ProductionPlan chainPlan = ProductionPlanner.plan(rubberRing, 8, barStock, stations, recipes);
        assertTrue(chainPlan.success, () -> "Rubber Bar -> Fluid Extractor -> Fluid Solidifier must succeed: " + chainPlan.missing);
        assertEquals(2, chainPlan.stages.size());
        assertEquals("gt.recipe.fluidextractor", chainPlan.stages.get(0).recipe.machineId);
        assertEquals(288, chainPlan.stages.get(0).expectedOutputCount);
        assertEquals("gt.recipe.fluidsolidifier", chainPlan.stages.get(1).recipe.machineId);

        // Case B: Player has Raw Rubber + Sulfur (and also Rubber Bars) -> Chemical Reactor (isRecycle=false) wins over remelt!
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
        // 1. Water Collector / Reservoir direct bucket scooping policy
        assertTrue(StationRegistry.WaterTankPolicy.isDirectBucketFillTankBlock("Railcraft:machine.alpha", 14));
        assertFalse(StationRegistry.WaterTankPolicy.isDirectBucketFillTankBlock("Railcraft:machine.alpha", 0),
                "Non-water-tank Railcraft alpha blocks (e.g. World Anchor / Steam Turbine) must not match");
        assertTrue(StationRegistry.WaterTankPolicy.isDirectBucketFillTankBlock("EnderIO:blockReservoir", 0));
        assertTrue(StationRegistry.WaterTankPolicy.isDirectBucketFillTankBlock("cookingforblockheads:sink", 0));
        assertFalse(StationRegistry.WaterTankPolicy.isDirectBucketFillTankBlock("bartworks:BWHeatedWaterPumpBlock", 0));
        assertTrue(StationRegistry.WaterTankPolicy.isWithinVerticalRange(72, 64),
                "Elevated rooftop 3x3x3 Railcraft Water Tank (+8 above feet) must be within scan range");
        assertFalse(StationRegistry.WaterTankPolicy.isWithinVerticalRange(90, 64));

        // 2. Binnie Compartment async SLOT_REG wait policy + generic storage tile names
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

        // 3. Double Chest canonical half deduplication symmetry
        BlockPos3 halfA = new BlockPos3(10, 64, 10);
        BlockPos3 halfB = new BlockPos3(11, 64, 10);
        assertTrue(StationRegistry.DoubleChestPolicy.isCanonicalHalf(halfA, halfB));
        assertFalse(StationRegistry.DoubleChestPolicy.isCanonicalHalf(halfB, halfA));
    }
}
