package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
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
 * 验证多阶段“机器优先”生产规划与工作台手工合成自动兜底回退的无头 JUnit 5 单元测试。
 */
class ProductionPlannerTest {
    private static final ItemKey COPPER_INGOT = ItemKey.of("gregtech:ingot_copper", 0, "Copper Ingot");
    private static final ItemKey TIN_INGOT = ItemKey.of("gregtech:ingot_tin", 0, "Tin Ingot");
    private static final ItemKey BRONZE_INGOT = ItemKey.of("gregtech:ingot_bronze", 0, "Bronze Ingot");
    private static final ItemKey BRONZE_PLATE = ItemKey.of("gregtech:plate_bronze", 0, "Bronze Plate");
    private static final ItemKey BRONZE_HULL = ItemKey.of("gregtech:bronze_hull", 0, "Bronze Machine Hull");
    private static final ItemKey IRON_INGOT = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
    private static final ItemKey IRON_BLOCK = ItemKey.of("minecraft:iron_block", 0, "Block of Iron");
    private static final ItemKey IRON_PLATE = ItemKey.of("gregtech:plate_iron", 0, "Iron Plate");
    private static final ItemKey OAK_PLANK = ItemKey.of("minecraft:planks", 0, "Oak Planks");
    private static final ItemKey STICK = ItemKey.of("minecraft:stick", 0, "Stick");
    private static final ItemKey TORCH = ItemKey.of("minecraft:torch", 0, "Torch");
    private static final ItemKey COAL = ItemKey.of("minecraft:coal", 0, "Coal");
    private static final ItemKey ADVANCED_CIRCUIT = ItemKey.of("gregtech:circuit_mv", 0, "Good Electronic Circuit");

    private static final ItemKey GT_HAMMER = ItemKey.of("gregtech:tool_hammer", ItemKey.WILDCARD_META, "Bronze Hammer");
    private static final ItemKey GT_WRENCH = ItemKey.of("gregtech:tool_wrench", ItemKey.WILDCARD_META, "Bronze Wrench");

    private static final class MapRecipeSource implements IRecipeSource {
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
    void diodeUsesTheAvailableGlassVariantFromTheExtractor() {
        MapRecipeSource recipes = new MapRecipeSource();
        ItemKey gtGlass = ItemKey.fluid("molten.glass");
        ItemKey tinkersGlass = ItemKey.fluid("glass.molten");
        ItemKey plastic = ItemKey.fluid("molten.plastic");
        ItemKey quartzite = ItemKey.of("gt:quartzite_dust");
        ItemKey wire = ItemKey.of("gt:fine_copper_wire");
        ItemKey powder = ItemKey.of("gt:small_gallium_arsenide_dust");
        ItemKey diode = ItemKey.of("gt:diode");
        recipes.add(new RecipeStep("melt", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor", 1, -1, 1,
                List.of(IngredientSpec.consumed(quartzite, 1)), List.of(), false, gtGlass, 72, List.of()));
        // GTNH Core 的 4 号组装机配方。三种流体各有自己的用量，林业的 glass 不能代替它们。
        for (IngredientSpec fluid : List.of(IngredientSpec.consumed(tinkersGlass, 1000),
                IngredientSpec.consumed(gtGlass, 288), IngredientSpec.consumed(plastic, 144))) {
            recipes.add(new RecipeStep("assemble:" + fluid.label, RecipeStep.Kind.GT_MACHINE,
                    "gt.recipe.assembler", 1, 4, 1, List.of(IngredientSpec.consumed(wire, 4),
                    IngredientSpec.consumed(powder, 1), IngredientSpec.circuit(4), fluid),
                    List.of(), false, diode, fluid.accepts(plastic) ? 4 : 2, List.of()));
        }
        List<WorldStation> stations = List.of(
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.fluidextractor", "提取机", 1, 1, -1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.assembler", "组装机", 1, 2, 4));
        ProductionPlan plan = ProductionPlanner.plan(diode, 1, Map.of(quartzite, 4, wire, 4, powder, 1),
                stations, recipes);
        assertTrue(plan.success, plan.summary);
        assertEquals(2, plan.stages.size());
        assertEquals(288, plan.stages.get(0).expectedOutputCount);
        assertEquals(gtGlass, plan.stages.get(0).recipe.primaryOutput);
        assertEquals(288, plan.stages.get(1).consumedInputs.get(gtGlass).intValue());
        assertEquals(4, plan.baseResourcesUsed.get(quartzite).intValue());
        ProductionPlan wrong = ProductionPlanner.plan(diode, 2,
                Map.of(ItemKey.fluid("glass"), 1000, wire, 4, powder, 1), stations, recipes);
        assertFalse(wrong.success, wrong.summary);
        ProductionPlan viaTinkers = ProductionPlanner.plan(diode, 2,
                Map.of(tinkersGlass, 1000, wire, 4, powder, 1), stations, recipes);
        assertTrue(viaTinkers.success, viaTinkers.summary);
        assertEquals(1000, viaTinkers.baseResourcesUsed.get(tinkersGlass).intValue());
        ProductionPlan viaPlastic = ProductionPlanner.plan(diode, 4,
                Map.of(plastic, 144, wire, 4, powder, 1), stations, recipes);
        assertTrue(viaPlastic.success, viaPlastic.summary);
        assertEquals(1, viaPlastic.stages.size());
        assertEquals(4, viaPlastic.stages.get(0).expectedOutputCount);
    }

    @Test
    void failedHopperOrderDoesNotRecommendTheChestGiftCycle() {
        ItemKey hopper = ItemKey.of("minecraft:hopper");
        ItemKey chest = ItemKey.of("minecraft:chest");
        ItemKey gift = ItemKey.of("test:gift");
        ItemKey orchid = ItemKey.of("test:orchid");
        MapRecipeSource source = new MapRecipeSource();
        source.add(new RecipeStep("grid:hopper", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumed(chest, 1), IngredientSpec.consumed(IRON_INGOT, 1)),
                List.of(), false, hopper, 1, List.of()));
        source.add(new RecipeStep("grid:unwrap", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumed(gift, 1)), List.of(), false, chest, 1, List.of()));
        source.add(new RecipeStep("grid:wrap", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumed(chest, 1), IngredientSpec.consumed(orchid, 1)),
                List.of(), false, gift, 1, List.of()));

        ProductionPlan blocked = ProductionPlanner.plan(hopper, 8, Map.of(), List.of(), source);
        assertFalse(blocked.success);
        assertTrue(blocked.hasFailedRoute());
        assertFalse(blocked.availabilitySummary().contains(gift.displayName));
        assertFalse(blocked.missing.stream().anyMatch(m -> orchid.equals(m.item)));
        assertTrue(blocked.stages.isEmpty());

        ProductionPlan shortOne = ProductionPlanner.plan(hopper, 8, Map.of(gift, 8, IRON_INGOT, 7), List.of(), source);
        assertFalse(shortOne.success);
        assertTrue(shortOne.missing.stream().anyMatch(m -> IRON_INGOT.equals(m.item) && m.missingCount == 1));
        ProductionPlan ready = ProductionPlanner.plan(hopper, 8, Map.of(gift, 8, IRON_INGOT, 8), List.of(), source);
        assertTrue(ready.success, ready.summary);
        assertFalse(ready.hasFailedRoute());
    }

    @Test
    void reservesExactIngredientBeforeFlexibleGridSlotAndChoosesStockedRecipe() {
        ItemKey out = ItemKey.of("test:board");
        ItemKey either = ItemKey.of("test:alternate");
        MapRecipeSource source = new MapRecipeSource();
        source.add(new RecipeStep("grid:missing", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumed(COPPER_INGOT, 1)), List.of(), false, out, 1, List.of()));
        source.add(new RecipeStep("grid:stock", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumedAny(List.of(IRON_PLATE, either), 1, "plate"),
                        IngredientSpec.consumed(IRON_PLATE, 1)), List.of(), false, out, 1, List.of()));
        ProductionPlan plan = ProductionPlanner.plan(out, 1, Map.of(IRON_PLATE, 1, either, 1), List.of(), source);
        assertTrue(plan.success, plan.summary);
        assertEquals("grid:stock", plan.rootTree.recipe.recipeId);
        assertEquals(Map.of(IRON_PLATE, 1, either, 1), plan.stages.get(0).consumedInputs);
        assertFalse(ProductionPlanner.plan(out, 1, Map.of(IRON_PLATE, 1), List.of(), source).success);
        assertEquals("grid:missing", ProductionPlanner.plan(out, 1, Map.of(COPPER_INGOT, 1), List.of(), source)
                .rootTree.recipe.recipeId);
    }

    @Test
    void additionalStockedOutputWithoutMatchingRecipeIsNotAMissingIngredient() {
        Map<ItemKey, Integer> stock = Map.of(IRON_PLATE, 10_000_000);
        ProductionPlan plan = ProductionPlanner.plan(IRON_PLATE, 1, true, stock, List.of(),
                new MapRecipeSource(), Map.of());
        assertFalse(plan.success);
        assertTrue(plan.hasUnmatchedStockedOutput());
        assertTrue(plan.missing.isEmpty());
        assertEquals(10_000_000, plan.rootTree.fromStockCount);
        assertTrue(ProductionPlanner.plan(IRON_PLATE, 1, false, stock, List.of(),
                new MapRecipeSource(), Map.of()).success);
    }
    @Test
    void treeChoiceChecksOrderQuantityAndKeepsStockedOreAlternatives() {
        MapRecipeSource source = new MapRecipeSource();
        RecipeStep grid = new RecipeStep("grid:hammer", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumedAny(List.of(IRON_INGOT, BRONZE_INGOT), 6, "metal")),
                List.of(), false, GT_HAMMER, 1, List.of());
        RecipeStep other = new RecipeStep("grid:other_hammer", RecipeStep.Kind.CRAFTING_2X2, grid.machineId,
                0, -1, 1, grid.inputs, List.of(), false, GT_HAMMER, 1, List.of());
        RecipeStep machine = new RecipeStep("machine:hammer", RecipeStep.Kind.GT_MACHINE, "gt.recipe.lathe",
                1, -1, 1, grid.inputs, List.of(), false, GT_HAMMER, 1, List.of());
        source.add(grid);
        source.add(other);
        source.add(machine);
        Map<ItemKey, Integer> stock = Map.of(BRONZE_INGOT, 6);
        assertEquals(List.of(grid, other), ProductionPlanner.recipeChoiceCandidates(
                GT_HAMMER, 1, stock, List.of(), source, null));
        String pin = PinnedRecipeSpec.encodeIndexedChoice(other);
        assertFalse(PinnedRecipeSpec.matchesExactRecipe(grid, pin));
        Map<String, String> pins = Map.of(GT_HAMMER.canonicalKey(), pin);
        ProductionPlan one = ProductionPlanner.plan(GT_HAMMER, 1, true, stock, List.of(), source, pins);
        assertTrue(one.success, one.summary);
        assertEquals("grid:other_hammer", one.rootTree.recipe.recipeId);
        assertEquals(stock, one.stages.get(0).consumedInputs);
        assertFalse(ProductionPlanner.plan(GT_HAMMER, 2, true, stock, List.of(), source, pins).success);
    }

    @Test
    void gridOrderUsesHigherYieldForSticksUnlessWorkbenchRecipeIsPinned() {
        ItemKey pick = ItemKey.of("minecraft:wooden_pickaxe");
        MapRecipeSource recipes = new MapRecipeSource();
        recipes.add(new RecipeStep("lathe:sticks", RecipeStep.Kind.GT_MACHINE, "gt.recipe.lathe", 1, -1, 20,
                List.of(IngredientSpec.consumed(OAK_PLANK, 1)), List.of(), false, STICK, 2, List.of()));
        recipes.add(new RecipeStep("grid:sticks", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                List.of(IngredientSpec.consumed(OAK_PLANK, 2)), List.of(), true, STICK, 2, List.of()));
        recipes.add(new RecipeStep("grid:pick", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                List.of(IngredientSpec.consumed(OAK_PLANK, 3), IngredientSpec.consumed(STICK, 2)),
                List.of(), true, pick, 1, List.of()));
        List<WorldStation> stations = List.of(WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Workbench"),
                WorldStation.gtMachine(new BlockPos3(6, 64, 0), "gt.recipe.lathe", "Lathe", 2, 101, -1));
        ProductionPlan enough = ProductionPlanner.plan(pick, 3, Map.of(OAK_PLANK, 15, STICK, 1), stations, recipes);
        assertTrue(enough.success, enough.summary);
        assertEquals("lathe:sticks", enough.stages.get(0).recipe.recipeId);
        ProductionPlan scarce = ProductionPlanner.plan(pick, 3, Map.of(OAK_PLANK, 12, STICK, 1), stations, recipes);
        assertTrue(scarce.success, scarce.summary);
        assertEquals("lathe:sticks", scarce.stages.get(0).recipe.recipeId);
        ProductionPlan pinned = ProductionPlanner.plan(pick, 3, true, Map.of(OAK_PLANK, 15), stations, recipes,
                Map.of(STICK.canonicalKey(), "grid:sticks"));
        assertTrue(pinned.success, pinned.summary);
        assertEquals("grid:sticks", pinned.stages.get(0).recipe.recipeId);
    }

    private static MapRecipeSource createBronzeChainRecipes() {
        MapRecipeSource src = new MapRecipeSource();

        // 1. 合金炉：3 铜 + 1 锡 -> 4 青铜锭（GT 蒸汽/LV 机器）
        src.add(new RecipeStep(
                "gt:alloy:bronze",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.alloysmelter",
                1, -1, 100,
                Arrays.asList(IngredientSpec.consumed(COPPER_INGOT, 3), IngredientSpec.consumed(TIN_INGOT, 1)),
                Collections.emptyList(), false,
                BRONZE_INGOT, 4, Collections.emptyList()
        ));

        // 2a. LV 卷板机：1 青铜锭 + 1 号编程电路 -> 1 青铜板
        src.add(new RecipeStep(
                "gt:bender:bronze_plate",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.metalbender",
                1, 1, 56,
                Arrays.asList(IngredientSpec.consumed(BRONZE_INGOT, 1), IngredientSpec.circuit(1)),
                Collections.emptyList(), false,
                BRONZE_PLATE, 1, Collections.emptyList()
        ));

        // 2b. 蒸汽锻造锤：3 青铜锭 -> 2 青铜板
        src.add(new RecipeStep(
                "gt:hammer:bronze_plate",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.hammer",
                1, -1, 60,
                Collections.singletonList(IngredientSpec.consumed(BRONZE_INGOT, 3)),
                Collections.emptyList(), false,
                BRONZE_PLATE, 2, Collections.emptyList()
        ));

        // 2c. 工作台手工兜底：2 青铜锭 + 锻造锤工具 -> 1 青铜板
        src.add(new RecipeStep(
                "craft:bronze_plate",
                RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table",
                0, -1, 1,
                Arrays.asList(
                        IngredientSpec.consumed(BRONZE_INGOT, 2),
                        IngredientSpec.tool(Collections.singletonList(GT_HAMMER), "Hammer")
                ),
                Collections.emptyList(), true,
                BRONZE_PLATE, 1, Collections.emptyList()
        ));

        // 3. 工作台组装：8 青铜板 + 扳手 -> 1 青铜机器外壳
        src.add(new RecipeStep(
                "craft:bronze_hull",
                RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table",
                0, -1, 1,
                Arrays.asList(
                        IngredientSpec.consumed(BRONZE_PLATE, 8),
                        IngredientSpec.tool(Collections.singletonList(GT_WRENCH), "Wrench")
                ),
                Collections.emptyList(), true,
                BRONZE_HULL, 1, Collections.emptyList()
        ));

        return src;
    }

    @Test
    void multiStageGtChainUsesMachinesThenCraftingStation() {
        MapRecipeSource recipes = createBronzeChainRecipes();

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(COPPER_INGOT, 12);
        stock.put(TIN_INGOT, 4);
        stock.put(GT_WRENCH, 1);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.alloysmelter", "Steam Alloy Smelter", 1, 101, -1),
                WorldStation.gtMachine(new BlockPos3(4, 64, 0), "gt.recipe.hammer", "Steam Forge Hammer", 1, 102, -1),
                WorldStation.craftingStation(new BlockPos3(6, 64, 0), "Crafting Station")
        );

        ProductionPlan plan = ProductionPlanner.plan(BRONZE_HULL, 1, stock, stations, recipes);
        assertTrue(plan.success, "Expected successful multi-stage plan: " + plan.summary);
        assertEquals(3, plan.stages.size(), "Expected Alloy Smelter -> Forge Hammer -> Crafting Station");

        // 阶段 1：3x 铜 + 1x 锡 -> 4x 青铜锭（执行 3 批 = 产出 12 锭）
        ProductionPlan.PlannedStage s1 = plan.stages.get(0);
        assertEquals("gt.recipe.alloysmelter", s1.station.machineId);
        assertEquals(3, s1.batches);
        assertEquals(12, s1.expectedOutputCount);

        // 阶段 2：3x 青铜锭 -> 2x 青铜板（执行 4 批 = 产出 8 板）
        ProductionPlan.PlannedStage s2 = plan.stages.get(1);
        assertEquals("gt.recipe.hammer", s2.station.machineId);
        assertEquals(4, s2.batches);
        assertEquals(8, s2.expectedOutputCount);

        // 阶段 3：8x 青铜板 + 扳手 -> 1x 青铜机器外壳
        ProductionPlan.PlannedStage s3 = plan.stages.get(2);
        assertEquals(StationType.CRAFTING_STATION, s3.station.type);
        assertEquals(1, s3.batches);
        assertEquals(1, s3.expectedOutputCount);
        assertTrue(s3.requiredTools.contains(GT_WRENCH));
    }

    @Test
    void fallsBackToCraftingStationWhenMachineAbsent() {
        MapRecipeSource recipes = createBronzeChainRecipes();

        // 既无蒸汽锻造锤也无卷板机 -> 必须自动降级回退至“工作台 + 手工锤”（2:1 耗材比）
        // 共需 16 个青铜锭 -> 合金炉运行 4 批 -> 消耗 12 铜 + 4 锡
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(COPPER_INGOT, 12);
        stock.put(TIN_INGOT, 4);
        stock.put(GT_HAMMER, 1);
        stock.put(GT_WRENCH, 1);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.alloysmelter", "Steam Alloy Smelter", 1, 101, -1),
                WorldStation.craftingStation(new BlockPos3(6, 64, 0), "Crafting Station")
        );

        ProductionPlan plan = ProductionPlanner.plan(BRONZE_HULL, 1, stock, stations, recipes);
        assertTrue(plan.success, "Expected fallback plan to succeed: " + plan.summary);
        assertEquals(3, plan.stages.size());

        // 阶段 1 依然使用合金炉冶炼（4 批 = 16 个青铜锭）
        assertEquals("gt.recipe.alloysmelter", plan.stages.get(0).station.machineId);
        assertEquals(4, plan.stages.get(0).batches);

        // 阶段 2 自动回退至工作台手工锤板（8 批 * 2 锭 + 锤子 -> 8 张青铜板）
        ProductionPlan.PlannedStage plateStage = plan.stages.get(1);
        assertEquals(StationType.CRAFTING_STATION, plateStage.station.type);
        assertEquals(8, plateStage.batches);
        assertEquals(8, plateStage.expectedOutputCount);
        assertTrue(plateStage.requiredTools.contains(GT_HAMMER));

        // 阶段 3 在工作台上组装机器外壳
        assertEquals(StationType.CRAFTING_STATION, plan.stages.get(2).station.type);
    }

    @Test
    void prefersMoreEfficientMachineWhenMultipleExist() {
        MapRecipeSource recipes = createBronzeChainRecipes();

        // 库存仅够造出 8 个青铜锭 -> 唯有 1:1 产率的卷板机能凑齐 8 张青铜板！
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(BRONZE_INGOT, 8);
        stock.put(GT_HAMMER, 1);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.hammer", "Steam Forge Hammer", 1, 102, -1),
                WorldStation.gtMachine(new BlockPos3(4, 64, 0), "gt.recipe.metalbender", "LV Bending Machine", 1, 201, 1),
                WorldStation.craftingStation(new BlockPos3(6, 64, 0), "Crafting Station")
        );

        ProductionPlan plan = ProductionPlanner.plan(BRONZE_PLATE, 8, stock, stations, recipes);
        assertTrue(plan.success, "Expected Bending Machine plan: " + plan.summary);
        assertEquals(1, plan.stages.size());
        assertEquals("gt.recipe.metalbender", plan.stages.get(0).station.machineId);
        assertEquals(8, plan.stages.get(0).batches);
    }

    @Test
    void respectsVoltageTierAndFallsBackWhenMachineTierTooLow() {
        MapRecipeSource recipes = new MapRecipeSource();

        // MV 组装机高阶配方（最低电压等级 minTier = 2）
        recipes.add(new RecipeStep(
                "gt:assembler:mv_circuit",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.assembler",
                2, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(BRONZE_PLATE, 2)),
                Collections.emptyList(), false,
                ADVANCED_CIRCUIT, 1, Collections.emptyList()
        ));
        // 工作台低阶兜底配方（需消耗 4 张青铜板）
        recipes.add(new RecipeStep(
                "craft:mv_circuit",
                RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(BRONZE_PLATE, 4)),
                Collections.emptyList(), true,
                ADVANCED_CIRCUIT, 1, Collections.emptyList()
        ));

        Map<ItemKey, Integer> stock = Collections.singletonMap(BRONZE_PLATE, 4);
        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.assembler", "LV Assembling Machine", 1, 210, -1),
                WorldStation.craftingStation(new BlockPos3(3, 64, 0), "Crafting Table")
        );

        ProductionPlan plan = ProductionPlanner.plan(ADVANCED_CIRCUIT, 1, stock, stations, recipes);
        assertTrue(plan.success, "Expected fallback to crafting station when only LV assembler present");
        assertEquals(1, plan.stages.size());
        assertEquals(StationType.CRAFTING_STATION, plan.stages.get(0).station.type);
    }

    @Test
    void prefersMachineWithMatchingConfiguredCircuit() {
        MapRecipeSource recipes = createBronzeChainRecipes();
        Map<ItemKey, Integer> stock = Collections.singletonMap(BRONZE_INGOT, 4);

        WorldStation benderC2 = WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.metalbender", "LV Bender #2", 1, 201, 2);
        WorldStation benderC1 = WorldStation.gtMachine(new BlockPos3(5, 64, 0), "gt.recipe.metalbender", "LV Bender #1", 1, 201, 1);

        ProductionPlan plan = ProductionPlanner.plan(BRONZE_PLATE, 4, stock, Arrays.asList(benderC2, benderC1), recipes);
        assertTrue(plan.success);
        assertEquals(benderC1.pos, plan.stages.get(0).station.pos,
                "Should prefer machine already configured with Circuit #1");
    }

    @Test
    void preservesNonConsumedGtToolAcrossMultiBatchCraft() {
        MapRecipeSource recipes = new MapRecipeSource();
        recipes.add(new RecipeStep(
                "craft:iron_plate",
                RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table",
                0, -1, 1,
                Arrays.asList(
                        IngredientSpec.consumed(IRON_INGOT, 2),
                        IngredientSpec.tool(Collections.singletonList(GT_HAMMER), "Hammer")
                ),
                Collections.emptyList(), true,
                IRON_PLATE, 1, Collections.emptyList()
        ));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(IRON_INGOT, 10);
        stock.put(GT_HAMMER, 1);

        List<WorldStation> stations = Collections.singletonList(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Crafting Table")
        );

        ProductionPlan plan = ProductionPlanner.plan(IRON_PLATE, 5, stock, stations, recipes);
        assertTrue(plan.success, "1 Hammer should suffice for 5 plate craft batches");
        assertEquals(5, plan.stages.get(0).batches);
        assertEquals(10, plan.stages.get(0).consumedInputs.get(IRON_INGOT));
        assertTrue(plan.stages.get(0).requiredTools.contains(GT_HAMMER));
    }

    @Test
    void reusesSurplusFromIntermediateStage() {
        MapRecipeSource recipes = new MapRecipeSource();
        // 2 木板 -> 4 木棍（2x2 随身合成）
        recipes.add(new RecipeStep(
                "craft:sticks",
                RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(OAK_PLANK, 2)),
                Collections.emptyList(), true,
                STICK, 4, Collections.emptyList()
        ));
        // 1 木棍 + 1 煤炭 -> 4 火把
        recipes.add(new RecipeStep(
                "craft:torches",
                RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table",
                0, -1, 1,
                Arrays.asList(IngredientSpec.consumed(STICK, 1), IngredientSpec.consumed(COAL, 1)),
                Collections.emptyList(), true,
                TORCH, 4, Collections.emptyList()
        ));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(OAK_PLANK, 2);
        stock.put(COAL, 4);

        // 制作 16 根火把 -> 需 4 根木棍 -> 只需合成 1 批木棍（消耗 2 块木板）！
        ProductionPlan plan = ProductionPlanner.plan(TORCH, 16, stock, Collections.emptyList(), recipes);
        assertTrue(plan.success);
        assertEquals(2, plan.stages.size());
        assertEquals(1, plan.stages.get(0).batches);
        assertEquals(4, plan.stages.get(1).batches);
    }

    @Test
    void handlesCyclesWithoutInfiniteLoopAndReportsMissing() {
        MapRecipeSource recipes = new MapRecipeSource();
        recipes.add(new RecipeStep(
                "craft:iron_block",
                RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(IRON_INGOT, 9)),
                Collections.emptyList(), true,
                IRON_BLOCK, 1, Collections.emptyList()
        ));
        recipes.add(new RecipeStep(
                "craft:iron_ingot_from_block",
                RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(IRON_BLOCK, 1)),
                Collections.emptyList(), false,
                IRON_INGOT, 9, Collections.emptyList()
        ));

        List<WorldStation> stations = Collections.singletonList(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Crafting Table")
        );

        ProductionPlan plan = ProductionPlanner.plan(IRON_BLOCK, 1, Collections.emptyMap(), stations, recipes);
        assertFalse(plan.success);
        assertFalse(plan.missing.isEmpty());
    }

    @Test
    void consolidatesDuplicateIntermediateStagesIntoSingleBulkBatch() {
        MapRecipeSource recipes = new MapRecipeSource();
        ItemKey gold = ItemKey.of("minecraft:gold_ingot", 0, "Gold Ingot");
        ItemKey silver = ItemKey.of("gt:silver_ingot", 0, "Silver Ingot");
        ItemKey electrum = ItemKey.of("gt:electrum_ingot", 0, "Electrum Ingot");
        ItemKey electrumPlate = ItemKey.of("gt:electrum_plate", 0, "Electrum Plate");
        ItemKey electrumWire = ItemKey.of("gt:electrum_wire", 0, "Electrum Wire");
        ItemKey ivBoard = ItemKey.of("gt:iv_board", 0, "IV Circuit Board");

        // 1 金 + 1 银 -> 2 琥珀金锭（合金炉）
        recipes.add(new RecipeStep(
                "gt:alloy:electrum", RecipeStep.Kind.GT_MACHINE, "gt.recipe.alloysmelter",
                1, -1, 100,
                Arrays.asList(IngredientSpec.consumed(gold, 1), IngredientSpec.consumed(silver, 1)),
                Collections.emptyList(), false, electrum, 2, Collections.emptyList()
        ));
        // 1 琥珀金锭 -> 1 琥珀金板（卷板机）
        recipes.add(new RecipeStep(
                "gt:bender:electrum_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.metalbender",
                1, 1, 40,
                Collections.singletonList(IngredientSpec.consumed(electrum, 1)),
                Collections.emptyList(), false, electrumPlate, 1, Collections.emptyList()
        ));
        // 1 琥珀金锭 -> 2 琥珀金导线（线材轧机）
        recipes.add(new RecipeStep(
                "gt:wiremill:electrum_wire", RecipeStep.Kind.GT_MACHINE, "gt.recipe.wiremill",
                1, 1, 40,
                Collections.singletonList(IngredientSpec.consumed(electrum, 1)),
                Collections.emptyList(), false, electrumWire, 2, Collections.emptyList()
        ));
        // 20 琥珀金板 + 72 琥珀金导线（需 36 锭） -> 1 块 IV 电路基板（总计需 56 个琥珀金锭！）
        recipes.add(new RecipeStep(
                "gt:assembler:iv_board", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                2, -1, 200,
                Arrays.asList(IngredientSpec.consumed(electrumPlate, 20), IngredientSpec.consumed(electrumWire, 72)),
                Collections.emptyList(), false, ivBoard, 1, Collections.emptyList()
        ));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(gold, 28);
        stock.put(silver, 28);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.alloysmelter", "HV Alloy Smelter", 3, 1, -1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.metalbender", "HV Bender", 3, 2, 1),
                WorldStation.gtMachine(new BlockPos3(3, 64, 0), "gt.recipe.wiremill", "HV Wiremill", 3, 3, 1),
                WorldStation.gtMachine(new BlockPos3(4, 64, 0), "gt.recipe.assembler", "HV Assembler", 3, 4, -1)
        );

        ProductionPlan plan = ProductionPlanner.plan(ivBoard, 1, stock, stations, recipes);
        assertTrue(plan.success, "Expected consolidated plan to succeed: " + plan.summary);
        // 全图应精确合并为 4 个阶段（1 次集中冶炼 56 锭 + 1 次压板 20 张 + 1 次轧线 72 根 + 1 次组装基板），绝不能拆碎成 5 个阶段！
        assertEquals(4, plan.stages.size(), "Duplicate Electrum Ingot stages must consolidate into 1 bulk stage: " + plan.stages);
        ProductionPlan.PlannedStage electrumStage = plan.stages.get(0);
        assertEquals(electrum, electrumStage.recipe.primaryOutput);
        assertEquals(28, electrumStage.batches);
        assertEquals(56, electrumStage.expectedOutputCount);
        assertEquals(28, electrumStage.consumedInputs.get(gold));
        assertEquals(28, electrumStage.consumedInputs.get(silver));
        // 卷板机（压板）与线材轧机（拉线）必须仅依赖阶段 0（琥珀金锭），从而实现双机并行加工！
        assertEquals(Collections.singleton(0), plan.stages.get(1).dependsOn);
        assertEquals(Collections.singleton(0), plan.stages.get(2).dependsOn);
        assertTrue(plan.stages.get(3).dependsOn.contains(1) && plan.stages.get(3).dependsOn.contains(2));
    }

    @Test
    void neverMeltsOrConsumesReservedMoldOrToolEvenWhenRecyclingRecipeExists() {
        MapRecipeSource recipes = new MapRecipeSource();
        ItemKey steelIngot = ItemKey.of("gt:steel_ingot", 0, "Steel Ingot");
        ItemKey moltenSteel = ItemKey.fluid("molten.steel", "Molten Steel");
        ItemKey moldPlate = ItemKey.of("gt:mold_plate", 32301, "Mold (Plate)");
        ItemKey moldIngot = ItemKey.of("gt:mold_ingot", 32306, "Mold (Ingot)");
        ItemKey blankCast = ItemKey.of("gt:blank_cast", 1, "Blank Cast");
        ItemKey polyPlate = ItemKey.of("gt:poly_plate", 0, "Polyethylene Sheet");
        ItemKey polyBar = ItemKey.of("gt:poly_bar", 0, "Polyethylene Bar");
        ItemKey moltenPoly = ItemKey.fluid("molten.plastic", "Molten Polyethylene");
        ItemKey finalCircuit = ItemKey.of("gt:final_circuit", 0, "Final Circuit");

        // 化模陷阱配方：1 个板模具 -> 576L 熔融钢（单次输入物品数甚至比 4 个钢锭还少！）
        recipes.add(new RecipeStep(
                "gt:fext:melt_mold_trap", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                1, -1, 40,
                Collections.singletonList(IngredientSpec.consumed(moldPlate, 1)),
                Collections.emptyList(), false, moltenSteel, 576, Collections.emptyList()
        ));
        // 正统钢锭熔融配方：1 钢锭 -> 144L 熔融钢
        recipes.add(new RecipeStep(
                "gt:fext:steel_ingot", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                1, -1, 40,
                Collections.singletonList(IngredientSpec.consumed(steelIngot, 1)),
                Collections.emptyList(), false, moltenSteel, 144, Collections.emptyList()
        ));
        // 制作锭模具 = 1 空白模具 + 576L 熔融钢
        recipes.add(new RecipeStep(
                "gt:solid:mold_ingot", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 40,
                Arrays.asList(IngredientSpec.consumed(blankCast, 1), IngredientSpec.consumed(moltenSteel, 576)),
                Collections.emptyList(), false, moldIngot, 1, Collections.emptyList()
        ));
        // 聚乙烯片 = 不消耗模具(板) + 144L 熔融聚乙烯
        recipes.add(new RecipeStep(
                "gt:solid:poly_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 40,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(moldPlate), IngredientSpec.consumed(moltenPoly, 144)),
                Collections.emptyList(), false, polyPlate, 1, Collections.emptyList()
        ));
        // 聚乙烯棒 = 不消耗模具(锭) + 144L 熔融聚乙烯
        recipes.add(new RecipeStep(
                "gt:solid:poly_bar", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 40,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(moldIngot), IngredientSpec.consumed(moltenPoly, 144)),
                Collections.emptyList(), false, polyBar, 1, Collections.emptyList()
        ));
        // 最终电路 = 1 聚乙烯片 + 1 聚乙烯棒
        recipes.add(new RecipeStep(
                "gt:asm:final", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, -1, 40,
                Arrays.asList(IngredientSpec.consumed(polyPlate, 1), IngredientSpec.consumed(polyBar, 1)),
                Collections.emptyList(), false, finalCircuit, 1, Collections.emptyList()
        ));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(moldPlate, 1); // 仓库里仅有唯一 1 个板模具 —— 绝不能为了凑钢水把它熔掉毁模！
        stock.put(steelIngot, 8);
        stock.put(blankCast, 1);
        stock.put(moltenPoly, 288);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.fluidextractor", "HV Fluid Extractor", 3, 1, -1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.fluidsolidifier", "HV Fluid Solidifier", 3, 2, -1),
                WorldStation.gtMachine(new BlockPos3(3, 64, 0), "gt.recipe.assembler", "HV Assembler", 3, 3, -1)
        );

        ProductionPlan plan = ProductionPlanner.plan(finalCircuit, 1, stock, stations, recipes);
        assertTrue(plan.success, "Expected plan to succeed without melting Mold (Plate): " + plan.summary);
        for (ProductionPlan.PlannedStage st : plan.stages) {
            assertFalse(st.consumedInputs.containsKey(moldPlate),
                    "Mold (Plate) must NEVER be consumed/melted by any stage! Offending stage: " + st);
        }
    }

    @Test
    void fluidSolidifierOver1000LReservesExactSolidifiableMarginAndProperDownstreamDeps() {
        MapRecipeSource recipes = new MapRecipeSource();
        ItemKey ethylene = ItemKey.fluid("ethylene", "Ethylene");
        ItemKey moltenPoly = ItemKey.fluid("molten.plastic", "Molten Polyethylene");
        ItemKey moldPlate = ItemKey.of("gt:mold_plate", 32301, "Mold (Plate)");
        ItemKey polySheet = ItemKey.of("gt:poly_sheet", 0, "Polyethylene Sheet");
        ItemKey capacitor = ItemKey.of("gt:capacitor", 0, "Capacitor");
        ItemKey wire = ItemKey.of("gt:wire", 0, "Wire");
        ItemKey board = ItemKey.of("gt:board", 0, "Final Board");

        // 大型化学反应釜 LCR：144L 乙烯 -> 144L 熔融聚乙烯
        recipes.add(new RecipeStep(
                "gt:lcr:molten_poly", RecipeStep.Kind.GT_MACHINE, "gt.recipe.largechemicalreactor",
                2, -1, 40,
                Collections.singletonList(IngredientSpec.consumed(ethylene, 144)),
                Collections.emptyList(), false, moltenPoly, 144, Collections.emptyList()
        ));
        // 流体固化机（纯流体输入 + 不消耗模具）：144L 熔融聚乙烯 -> 1 聚乙烯片
        recipes.add(new RecipeStep(
                "gt:solid:poly_sheet", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 20,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(moldPlate), IngredientSpec.consumed(moltenPoly, 144)),
                Collections.emptyList(), false, polySheet, 1, Collections.emptyList()
        ));
        // 组装机（含固体导线输入 -> 非纯流体固化）：1 导线 + 144L 熔融聚乙烯 -> 1 电容
        recipes.add(new RecipeStep(
                "gt:asm:capacitor", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, -1, 20,
                Arrays.asList(IngredientSpec.consumed(wire, 1), IngredientSpec.consumed(moltenPoly, 144)),
                Collections.emptyList(), false, capacitor, 1, Collections.emptyList()
        ));
        // 最终电路板 = 15 张聚乙烯片(2160L) + 3 个电容(432L)
        recipes.add(new RecipeStep(
                "gt:asm:board", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                2, -1, 40,
                Arrays.asList(IngredientSpec.consumed(polySheet, 15), IngredientSpec.consumed(capacitor, 3)),
                Collections.emptyList(), false, board, 1, Collections.emptyList()
        ));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(ethylene, 10000);
        stock.put(moldPlate, 1);
        stock.put(wire, 10);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.largechemicalreactor", "LCR", 3, 1, -1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.fluidsolidifier", "Fluid Solidifier", 3, 2, -1),
                WorldStation.gtMachine(new BlockPos3(3, 64, 0), "gt.recipe.assembler", "Assembler", 3, 3, -1)
        );

        ProductionPlan plan = ProductionPlanner.plan(board, 1, stock, stations, recipes);
        assertTrue(plan.success, "Plan should succeed: " + plan.summary);

        // 15 张片 = 2160L (>1000L) -> 向上取整至 3000L 桶 -> 折算最大可整除固化倍数 = (3000/144)*144 = 2880L（仅多备 720L 而非 840L！）
        // 加上 3 个电容所需的 432L -> 整个计划制备的熔融聚乙烯总量必须精确等于 2880 + 432 = 3312L！
        int totalMoltenPolyProduced = 0;
        for (ProductionPlan.PlannedStage s : plan.stages) {
            if (moltenPoly.equals(s.recipe.primaryOutput)) {
                totalMoltenPolyProduced += s.expectedOutputCount;
            }
        }
        assertEquals(2880 + 432, totalMoltenPolyProduced,
                "Expected 2880L (2160+720 solidifiable margin) + 432L (capacitors) = 3312L total Molten Polyethylene: " + plan.stages);
    }

    @Test
    void fluidSolidifierUnder1000LUsesExact1To1AndStaysUnmergedFromBulkPool() {
        MapRecipeSource recipes = new MapRecipeSource();
        ItemKey steelIngot = ItemKey.of("gt:steel_ingot", 0, "Steel Ingot");
        ItemKey moltenSteel = ItemKey.fluid("molten.steel", "Molten Steel");
        ItemKey moldPlate = ItemKey.of("gt:mold_plate", 32301, "Mold (Plate)");
        ItemKey steelSheet = ItemKey.of("gt:steel_sheet", 0, "Steel Sheet");
        ItemKey hull = ItemKey.of("gt:hull", 0, "Steel Hull");
        ItemKey frame = ItemKey.of("gt:frame", 0, "Frame");
        ItemKey machine = ItemKey.of("gt:machine", 0, "Machine");

        // 1 钢锭 -> 144L 熔融钢
        recipes.add(new RecipeStep(
                "gt:fext:steel", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                1, -1, 20,
                Collections.singletonList(IngredientSpec.consumed(steelIngot, 1)),
                Collections.emptyList(), false, moltenSteel, 144, Collections.emptyList()
        ));
        // 流体固化机（纯流体 + 模具）：144L 熔融钢 -> 1 钢片（4 张 = 576L <= 1000L -> 精确 1:1 定量熔融！）
        recipes.add(new RecipeStep(
                "gt:solid:steel_sheet", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 20,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(moldPlate), IngredientSpec.consumed(moltenSteel, 144)),
                Collections.emptyList(), false, steelSheet, 1, Collections.emptyList()
        ));
        // 大宗流体组装消费端：1 框架 + 2880L 熔融钢 -> 1 钢制机身
        recipes.add(new RecipeStep(
                "gt:asm:hull", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, -1, 20,
                Arrays.asList(IngredientSpec.consumed(frame, 1), IngredientSpec.consumed(moltenSteel, 2880)),
                Collections.emptyList(), false, hull, 1, Collections.emptyList()
        ));
        // 目标机器 = 4 张钢片（精确 576L！） + 1 个钢制机身（大宗 2880L）
        recipes.add(new RecipeStep(
                "gt:asm:machine", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, -1, 20,
                Arrays.asList(IngredientSpec.consumed(steelSheet, 4), IngredientSpec.consumed(hull, 1)),
                Collections.emptyList(), false, machine, 1, Collections.emptyList()
        ));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(steelIngot, 30);
        stock.put(moldPlate, 1);
        stock.put(frame, 1);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.fluidextractor", "Fluid Extractor", 3, 1, -1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.fluidsolidifier", "Fluid Solidifier", 3, 2, -1),
                WorldStation.gtMachine(new BlockPos3(3, 64, 0), "gt.recipe.assembler", "Assembler", 3, 3, -1)
        );

        ProductionPlan plan = ProductionPlanner.plan(machine, 1, stock, stations, recipes);
        assertTrue(plan.success, "Plan should succeed: " + plan.summary);

        boolean foundExact576Stage = false;
        int totalSteelMelted = 0;
        for (ProductionPlan.PlannedStage s : plan.stages) {
            if (moltenSteel.equals(s.recipe.primaryOutput)) {
                totalSteelMelted += s.expectedOutputCount;
                if (s.expectedOutputCount == 576) {
                    foundExact576Stage = true;
                }
            }
        }
        assertTrue(foundExact576Stage,
                "Exact 576L small batch for Fluid Solidifier must remain unmerged from 2880L bulk pool! Stages: " + plan.stages);
        assertEquals(576 + 2880, totalSteelMelted, "Zero extra Steel should be wasted: " + plan.stages);
    }

    @Test
    void fluidSolidifierUnder1000LWithExistingBulkPoolSplitsDedicatedExact144LBatch() {
        MapRecipeSource recipes = new MapRecipeSource();
        ItemKey ptIngot = ItemKey.of("gt:platinum_ingot", 0, "Platinum Ingot");
        ItemKey moltenPt = ItemKey.fluid("molten.platinum", "Molten Platinum");
        ItemKey moldPlate = ItemKey.of("gt:mold_plate", 32301, "Mold (Plate)");
        ItemKey ptPlate = ItemKey.of("gt:platinum_plate", 0, "Platinum Plate");

        // 1 铂锭 -> 144L 熔融铂
        recipes.add(new RecipeStep(
                "gt:fext:platinum", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                1, -1, 20,
                Collections.singletonList(IngredientSpec.consumed(ptIngot, 1)),
                Collections.emptyList(), false, moltenPt, 144, Collections.emptyList()
        ));
        // 流体固化机（纯流体 + 模具）：144L 熔融铂 -> 1 铂板
        recipes.add(new RecipeStep(
                "gt:solid:pt_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 20,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(moldPlate), IngredientSpec.consumed(moltenPt, 144)),
                Collections.emptyList(), false, ptPlate, 1, Collections.emptyList()
        ));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(moltenPt, 3000); // 箱子里已有 3000L 现成熔融铂大宗库存（3 个 1000L 满单元）！
        stock.put(ptIngot, 2);     // 同时仓库里还有原生铂锭可用于单独精确熔出 144L 小批次！
        stock.put(moldPlate, 1);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.fluidextractor", "Fluid Extractor", 3, 1, -1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.fluidsolidifier", "Fluid Solidifier", 3, 2, -1)
        );

        ProductionPlan plan = ProductionPlanner.plan(ptPlate, 1, stock, stations, recipes);
        assertTrue(plan.success, "Plan should succeed: " + plan.summary);

        // 必须单独拆分出一个 144L 流体提取阶段供固化机使用，严禁把 1000L 满单元倒进固化机造成余液滞留浪费！
        assertEquals(2, plan.stages.size(), "Expected dedicated 144L melt + 1x solidifier stages: " + plan.stages);
        assertEquals(moltenPt, plan.stages.get(0).recipe.primaryOutput);
        assertEquals(144, plan.stages.get(0).expectedOutputCount);
        assertTrue(plan.stages.get(1).dependsOn.contains(0),
                "Fluid Solidifier must depend on its dedicated 144L small-batch producer: " + plan.stages);
    }

    @Test
    void bronzeSteamSingleblockRejectsCircuitRequiredRecipes() {
        MapRecipeSource recipes = new MapRecipeSource();
        ItemKey glassDust = ItemKey.of("gregtech:gt.metaitem.01", 2890, "Glass Dust");
        ItemKey quietClearGlass = ItemKey.of("EnderIO:blockFusedQuartz", 1, "Quite Clear Glass");

        recipes.add(new RecipeStep(
                "gt:alloysmelter:quite_clear_glass",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.alloysmelter",
                1, 1, 500,
                Arrays.asList(IngredientSpec.consumed(glassDust, 3), IngredientSpec.circuit(1)),
                Collections.emptyList(), false,
                quietClearGlass, 1, Collections.emptyList()
        ));

        Map<ItemKey, Integer> stock = Collections.singletonMap(glassDust, 18);
        WorldStation bronzeSmelter = WorldStation.gtMachine(
                new BlockPos3(1, 64, 0), "gt.recipe.alloysmelter", "Steam Alloy Smelter", 1, 118, -1)
                .withExtraTag("gt:steam_bronze").withExtraTag("gt:no_circuit");
        WorldStation lvSmelter = WorldStation.gtMachine(
                new BlockPos3(2, 64, 0), "gt.recipe.alloysmelter", "Basic Alloy Smelter", 1, 311, -1);

        // 青铜蒸汽合金炉没有编程电路槽 -> 必须拒绝需要 1 号电路的配方！
        ProductionPlan steamPlan = ProductionPlanner.plan(quietClearGlass, 1, stock,
                Collections.singletonList(bronzeSmelter), recipes);
        assertFalse(steamPlan.success, "Bronze Steam singleblock must not accept Circuit #1 recipes!");

        // 电动 LV 合金炉支持编程电路槽 -> 正常接纳该配方！
        ProductionPlan lvPlan = ProductionPlanner.plan(quietClearGlass, 1, stock,
                Collections.singletonList(lvSmelter), recipes);
        assertTrue(lvPlan.success, "LV Electric Alloy Smelter should accept Circuit #1 recipe: " + lvPlan.summary);
        assertEquals(lvSmelter.pos, lvPlan.stages.get(0).station.pos);
    }

    @Test
    void cauldronStationPassesReachabilityStationCheckAndSteamRejectsCircuit() {
        WorldStation cauldron = WorldStation.cauldron(new BlockPos3(0, 64, 0));
        assertTrue(InGameRecipeSource.anyStationCanRun(
                Collections.singletonList(cauldron), "gt.recipe.cauldron", 0, 0, false, -1, 0, 0, 1, 1),
                "Cauldron must pass Horn-SAT anyStationCanRun so washed dusts (Calcite, Gypsum) are reachable!");

        WorldStation bronzeSmelter = WorldStation.gtMachine(
                new BlockPos3(1, 64, 0), "gt.recipe.alloysmelter", "Steam Alloy Smelter", 1, 118, -1)
                .withExtraTag("gt:steam_bronze").withExtraTag("gt:no_circuit");
        assertTrue(InGameRecipeSource.anyStationCanRun(
                Collections.singletonList(bronzeSmelter), "gt.recipe.alloysmelter", 1, 0, false, -1, 0, 0, 2, 1),
                "Bronze Steam Alloy Smelter must pass circuit-free recipes");
        assertFalse(InGameRecipeSource.anyStationCanRun(
                Collections.singletonList(bronzeSmelter), "gt.recipe.alloysmelter", 1, 0, false, 1, 0, 0, 1, 1),
                "Bronze Steam Alloy Smelter must fail Horn-SAT reachability for Circuit #1 recipes");
    }

    @Test
    void sixSlotSingleblockMixerRejectsSevenInputRecipeAndUsesThreeInputAlternative() {
        MapRecipeSource recipes = new MapRecipeSource();
        ItemKey energeticDust = ItemKey.of("gregtech:gt.metaitem.01", 2366, "Energetic Alloy Dust");
        ItemKey conductiveDust = ItemKey.of("gregtech:gt.metaitem.01", 2369, "Conductive Iron Dust");
        ItemKey goldDust = ItemKey.of("gregtech:gt.metaitem.01", 2086, "Gold Dust");
        ItemKey blackSteelDust = ItemKey.of("gregtech:gt.metaitem.01", 2334, "Black Steel Dust");
        ItemKey d1 = ItemKey.of("minecraft:redstone", 0, "Redstone");
        ItemKey d2 = ItemKey.of("gregtech:gt.metaitem.01", 2020, "Silicon Dust");
        ItemKey d3 = ItemKey.of("gregtech:gt.metaitem.01", 2535, "Coal Dust");
        ItemKey d4 = ItemKey.of("gregtech:gt.metaitem.01", 2032, "Iron Dust");
        ItemKey d5 = ItemKey.of("gregtech:gt.metaitem.01", 2054, "Silver Dust");

        // 7 种固体输入的复杂搅拌配方（必须走多方块或 9 槽搅拌机）
        recipes.add(new RecipeStep(
                "gt:mixer:energetic_7in",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.mixer",
                3, 1, 400,
                Arrays.asList(
                        IngredientSpec.consumed(d1, 1),
                        IngredientSpec.consumed(d2, 1),
                        IngredientSpec.consumed(d3, 1),
                        IngredientSpec.consumed(d4, 3),
                        IngredientSpec.consumed(d5, 3),
                        IngredientSpec.consumed(goldDust, 9),
                        IngredientSpec.consumed(blackSteelDust, 9),
                        IngredientSpec.circuit(17)),
                Collections.emptyList(), false,
                energeticDust, 27, Collections.emptyList()
        ));
        // 3 种固体输入的常规搅拌配方（6 槽单方块 HV 搅拌机即可容纳）
        recipes.add(new RecipeStep(
                "gt:mixer:energetic_3in",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.mixer",
                0, 1, 100,
                Arrays.asList(
                        IngredientSpec.consumed(conductiveDust, 1),
                        IngredientSpec.consumed(goldDust, 1),
                        IngredientSpec.consumed(blackSteelDust, 1),
                        IngredientSpec.circuit(2)),
                Collections.emptyList(), false,
                energeticDust, 3, Collections.emptyList()
        ));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(conductiveDust, 10);
        stock.put(goldDust, 20);
        stock.put(blackSteelDust, 20);
        stock.put(d1, 10);
        stock.put(d2, 10);
        stock.put(d3, 10);
        stock.put(d4, 10);
        stock.put(d5, 10);

        WorldStation hvMixer6 = WorldStation.gtMachine(
                new BlockPos3(0, 64, 0), "gt.recipe.mixer", "HV Mixer", 3, 583, -1)
                .withExtraTag("gt:in_slots=6").withExtraTag("gt:out_slots=4");

        assertFalse(InGameRecipeSource.anyStationCanRun(
                Collections.singletonList(hvMixer6), "gt.recipe.mixer", 3, 0, false, 17, 0, 0, 7, 1),
                "6-slot singleblock HV Mixer must reject 7-input recipe in Horn-SAT reachability");
        assertTrue(InGameRecipeSource.anyStationCanRun(
                Collections.singletonList(hvMixer6), "gt.recipe.mixer", 0, 0, false, 2, 0, 0, 3, 1),
                "6-slot singleblock HV Mixer must accept 3-input recipe");

        ProductionPlan plan = ProductionPlanner.plan(energeticDust, 3, stock,
                Collections.singletonList(hvMixer6), recipes);
        assertTrue(plan.success, "Expected planner to select 3-input recipe: " + plan.summary);
        assertEquals("gt:mixer:energetic_3in", plan.stages.get(0).recipe.recipeId);
    }
}
