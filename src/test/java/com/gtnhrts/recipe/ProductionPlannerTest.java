package com.gtnhrts.recipe;

import com.gtnhrts.baritone.api.BlockPos3;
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
 * Headless JUnit 5 tests verifying multi-stage machine-first production planning
 * and automatic Crafting Station fallback.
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

    private static MapRecipeSource createBronzeChainRecipes() {
        MapRecipeSource src = new MapRecipeSource();

        // 1. Alloy Smelter: 3 Copper + 1 Tin -> 4 Bronze Ingots (GT Steam/LV machine)
        src.add(new RecipeStep(
                "gt:alloy:bronze",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.alloysmelter",
                1, -1, 100,
                Arrays.asList(IngredientSpec.consumed(COPPER_INGOT, 3), IngredientSpec.consumed(TIN_INGOT, 1)),
                Collections.emptyList(), false,
                BRONZE_INGOT, 4, Collections.emptyList()
        ));

        // 2a. LV Bending Machine: 1 Bronze Ingot + Circuit #1 -> 1 Bronze Plate
        src.add(new RecipeStep(
                "gt:bender:bronze_plate",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.metalbender",
                1, 1, 56,
                Arrays.asList(IngredientSpec.consumed(BRONZE_INGOT, 1), IngredientSpec.circuit(1)),
                Collections.emptyList(), false,
                BRONZE_PLATE, 1, Collections.emptyList()
        ));

        // 2b. Steam Forge Hammer: 3 Bronze Ingots -> 2 Bronze Plates
        src.add(new RecipeStep(
                "gt:hammer:bronze_plate",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.hammer",
                1, -1, 60,
                Collections.singletonList(IngredientSpec.consumed(BRONZE_INGOT, 3)),
                Collections.emptyList(), false,
                BRONZE_PLATE, 2, Collections.emptyList()
        ));

        // 2c. Crafting Station fallback: 2 Bronze Ingots + Hard Hammer -> 1 Bronze Plate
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

        // 3. Crafting Station: 8 Bronze Plates + Wrench -> 1 Bronze Machine Hull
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

        // Stage 1: 3x Copper + 1x Tin -> 4x Bronze Ingot (3 batches = 12 ingots)
        ProductionPlan.PlannedStage s1 = plan.stages.get(0);
        assertEquals("gt.recipe.alloysmelter", s1.station.machineId);
        assertEquals(3, s1.batches);
        assertEquals(12, s1.expectedOutputCount);

        // Stage 2: 3x Bronze Ingot -> 2x Bronze Plate (4 batches = 8 plates)
        ProductionPlan.PlannedStage s2 = plan.stages.get(1);
        assertEquals("gt.recipe.hammer", s2.station.machineId);
        assertEquals(4, s2.batches);
        assertEquals(8, s2.expectedOutputCount);

        // Stage 3: 8x Bronze Plate + Wrench -> 1x Bronze Machine Hull
        ProductionPlan.PlannedStage s3 = plan.stages.get(2);
        assertEquals(StationType.CRAFTING_STATION, s3.station.type);
        assertEquals(1, s3.batches);
        assertEquals(1, s3.expectedOutputCount);
        assertTrue(s3.requiredTools.contains(GT_WRENCH));
    }

    @Test
    void fallsBackToCraftingStationWhenMachineAbsent() {
        MapRecipeSource recipes = createBronzeChainRecipes();

        // No Forge Hammer and no Bending Machine -> must fall back to Crafting Station + Hard Hammer (2:1 ratio)
        // Needs 16 Bronze Ingots -> 4 Alloy Smelter batches -> 12 Copper + 4 Tin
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

        // Stage 1 still uses Alloy Smelter (4 batches = 16 Bronze Ingots)
        assertEquals("gt.recipe.alloysmelter", plan.stages.get(0).station.machineId);
        assertEquals(4, plan.stages.get(0).batches);

        // Stage 2 automatically fell back to Crafting Station (8 batches of 2 ingots + Hammer -> 8 plates)
        ProductionPlan.PlannedStage plateStage = plan.stages.get(1);
        assertEquals(StationType.CRAFTING_STATION, plateStage.station.type);
        assertEquals(8, plateStage.batches);
        assertEquals(8, plateStage.expectedOutputCount);
        assertTrue(plateStage.requiredTools.contains(GT_HAMMER));

        // Stage 3 crafts the hull on Crafting Station
        assertEquals(StationType.CRAFTING_STATION, plan.stages.get(2).station.type);
    }

    @Test
    void prefersMoreEfficientMachineWhenMultipleExist() {
        MapRecipeSource recipes = createBronzeChainRecipes();

        // Only 8 Bronze Ingots available -> only Bending Machine (1:1) can yield 8 plates!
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

        // MV Assembler recipe (minTier = 2)
        recipes.add(new RecipeStep(
                "gt:assembler:mv_circuit",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.assembler",
                2, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(BRONZE_PLATE, 2)),
                Collections.emptyList(), false,
                ADVANCED_CIRCUIT, 1, Collections.emptyList()
        ));
        // Crafting Station fallback (needs 4 bronze plates)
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
        // 2 Planks -> 4 Sticks (2x2 craft)
        recipes.add(new RecipeStep(
                "craft:sticks",
                RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(OAK_PLANK, 2)),
                Collections.emptyList(), true,
                STICK, 4, Collections.emptyList()
        ));
        // 1 Stick + 1 Coal -> 4 Torches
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

        // Make 16 Torches -> needs 4 Sticks -> only 1 Stick batch (2 Planks) needed!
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

        // 1 Gold + 1 Silver -> 2 Electrum Ingot (Alloy Smelter)
        recipes.add(new RecipeStep(
                "gt:alloy:electrum", RecipeStep.Kind.GT_MACHINE, "gt.recipe.alloysmelter",
                1, -1, 100,
                Arrays.asList(IngredientSpec.consumed(gold, 1), IngredientSpec.consumed(silver, 1)),
                Collections.emptyList(), false, electrum, 2, Collections.emptyList()
        ));
        // 1 Electrum -> 1 Electrum Plate (Bender)
        recipes.add(new RecipeStep(
                "gt:bender:electrum_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.metalbender",
                1, 1, 40,
                Collections.singletonList(IngredientSpec.consumed(electrum, 1)),
                Collections.emptyList(), false, electrumPlate, 1, Collections.emptyList()
        ));
        // 1 Electrum -> 2 Electrum Wire (Wiremill)
        recipes.add(new RecipeStep(
                "gt:wiremill:electrum_wire", RecipeStep.Kind.GT_MACHINE, "gt.recipe.wiremill",
                1, 1, 40,
                Collections.singletonList(IngredientSpec.consumed(electrum, 1)),
                Collections.emptyList(), false, electrumWire, 2, Collections.emptyList()
        ));
        // 20 Electrum Plate + 72 Electrum Wire (needs 36 Electrum) -> 1 IV Circuit Board (total = 56 Electrum Ingots!)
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
        // Should be EXACTLY 4 stages (1 bulk Electrum 56x + 1 Plate 20x + 1 Wire 72x + 1 IV Board), NOT 5 fragmented stages!
        assertEquals(4, plan.stages.size(), "Duplicate Electrum Ingot stages must consolidate into 1 bulk stage: " + plan.stages);
        ProductionPlan.PlannedStage electrumStage = plan.stages.get(0);
        assertEquals(electrum, electrumStage.recipe.primaryOutput);
        assertEquals(28, electrumStage.batches);
        assertEquals(56, electrumStage.expectedOutputCount);
        assertEquals(28, electrumStage.consumedInputs.get(gold));
        assertEquals(28, electrumStage.consumedInputs.get(silver));
        // Both Bender (plate) and Wiremill (wire) must depend ONLY on stage 0 (Electrum), so they run in parallel!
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

        // Melting trap: 1 Mold (Plate) -> 576L Molten Steel (smaller consumedInputsPerOutput than 4x Steel Ingot!)
        recipes.add(new RecipeStep(
                "gt:fext:melt_mold_trap", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                1, -1, 40,
                Collections.singletonList(IngredientSpec.consumed(moldPlate, 1)),
                Collections.emptyList(), false, moltenSteel, 576, Collections.emptyList()
        ));
        // Legitimate ingot melt: 1 Steel Ingot -> 144L Molten Steel
        recipes.add(new RecipeStep(
                "gt:fext:steel_ingot", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                1, -1, 40,
                Collections.singletonList(IngredientSpec.consumed(steelIngot, 1)),
                Collections.emptyList(), false, moltenSteel, 144, Collections.emptyList()
        ));
        // Mold (Ingot) = 1 Blank Cast + 576L Molten Steel
        recipes.add(new RecipeStep(
                "gt:solid:mold_ingot", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 40,
                Arrays.asList(IngredientSpec.consumed(blankCast, 1), IngredientSpec.consumed(moltenSteel, 576)),
                Collections.emptyList(), false, moldIngot, 1, Collections.emptyList()
        ));
        // Polyethylene Sheet = non-consumed Mold (Plate) + 144L Molten Polyethylene
        recipes.add(new RecipeStep(
                "gt:solid:poly_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 40,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(moldPlate), IngredientSpec.consumed(moltenPoly, 144)),
                Collections.emptyList(), false, polyPlate, 1, Collections.emptyList()
        ));
        // Polyethylene Bar = non-consumed Mold (Ingot) + 144L Molten Polyethylene
        recipes.add(new RecipeStep(
                "gt:solid:poly_bar", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 40,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(moldIngot), IngredientSpec.consumed(moltenPoly, 144)),
                Collections.emptyList(), false, polyBar, 1, Collections.emptyList()
        ));
        // Final Circuit = 1 Polyethylene Sheet + 1 Polyethylene Bar
        recipes.add(new RecipeStep(
                "gt:asm:final", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, -1, 40,
                Arrays.asList(IngredientSpec.consumed(polyPlate, 1), IngredientSpec.consumed(polyBar, 1)),
                Collections.emptyList(), false, finalCircuit, 1, Collections.emptyList()
        ));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(moldPlate, 1); // ONLY 1 Mold (Plate) in stock — MUST NEVER be melted!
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

        // LCR: 144L Ethylene -> 144L Molten Polyethylene
        recipes.add(new RecipeStep(
                "gt:lcr:molten_poly", RecipeStep.Kind.GT_MACHINE, "gt.recipe.largechemicalreactor",
                2, -1, 40,
                Collections.singletonList(IngredientSpec.consumed(ethylene, 144)),
                Collections.emptyList(), false, moltenPoly, 144, Collections.emptyList()
        ));
        // Fluid Solidifier (fluid-only + non-consumed Mold): 144L Molten Poly -> 1 Polyethylene Sheet
        recipes.add(new RecipeStep(
                "gt:solid:poly_sheet", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 20,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(moldPlate), IngredientSpec.consumed(moltenPoly, 144)),
                Collections.emptyList(), false, polySheet, 1, Collections.emptyList()
        ));
        // Assembler (has solid input Wire -> NOT fluid-only): 1 Wire + 144L Molten Poly -> 1 Capacitor
        recipes.add(new RecipeStep(
                "gt:asm:capacitor", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, -1, 20,
                Arrays.asList(IngredientSpec.consumed(wire, 1), IngredientSpec.consumed(moltenPoly, 144)),
                Collections.emptyList(), false, capacitor, 1, Collections.emptyList()
        ));
        // Final Board = 15 Polyethylene Sheets (2160L) + 3 Capacitors (432L)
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

        // 15 sheets = 2160L (>1000L) -> ceil to 3000L -> exact solidifiable multiple = (3000/144)*144 = 2880L (+720L, NOT +840L!)
        // + 3 capacitors = 432L -> total Molten Polyethylene produced across plan must be 2880 + 432 = 3312L!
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

        // 1 Steel Ingot -> 144L Molten Steel
        recipes.add(new RecipeStep(
                "gt:fext:steel", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                1, -1, 20,
                Collections.singletonList(IngredientSpec.consumed(steelIngot, 1)),
                Collections.emptyList(), false, moltenSteel, 144, Collections.emptyList()
        ));
        // Fluid Solidifier (fluid-only + Mold): 144L Molten Steel -> 1 Steel Sheet (4x = 576L <= 1000L -> exact 1:1!)
        recipes.add(new RecipeStep(
                "gt:solid:steel_sheet", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 20,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(moldPlate), IngredientSpec.consumed(moltenSteel, 144)),
                Collections.emptyList(), false, steelSheet, 1, Collections.emptyList()
        ));
        // Bulk Assembler consumer: 1 Frame + 2880L Molten Steel -> 1 Steel Hull
        recipes.add(new RecipeStep(
                "gt:asm:hull", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, -1, 20,
                Arrays.asList(IngredientSpec.consumed(frame, 1), IngredientSpec.consumed(moltenSteel, 2880)),
                Collections.emptyList(), false, hull, 1, Collections.emptyList()
        ));
        // Machine = 4 Steel Sheets (576L exact!) + 1 Steel Hull (2880L bulk)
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

        // 1 Platinum Ingot -> 144L Molten Platinum
        recipes.add(new RecipeStep(
                "gt:fext:platinum", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                1, -1, 20,
                Collections.singletonList(IngredientSpec.consumed(ptIngot, 1)),
                Collections.emptyList(), false, moltenPt, 144, Collections.emptyList()
        ));
        // Fluid Solidifier (fluid-only + Mold): 144L Molten Platinum -> 1 Platinum Plate
        recipes.add(new RecipeStep(
                "gt:solid:pt_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidsolidifier",
                1, -1, 20,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(moldPlate), IngredientSpec.consumed(moltenPt, 144)),
                Collections.emptyList(), false, ptPlate, 1, Collections.emptyList()
        ));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(moltenPt, 3000); // Bulk 3000L pool already exists in chests (3x 1000L cells)!
        stock.put(ptIngot, 2);     // Also have raw Platinum Ingot to split a dedicated 144L batch!
        stock.put(moldPlate, 1);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.fluidextractor", "Fluid Extractor", 3, 1, -1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.fluidsolidifier", "Fluid Solidifier", 3, 2, -1)
        );

        ProductionPlan plan = ProductionPlanner.plan(ptPlate, 1, stock, stations, recipes);
        assertTrue(plan.success, "Plan should succeed: " + plan.summary);

        // Must split a dedicated 144L Fluid Extractor stage and make Fluid Solidifier depend on it (0L bulk waste!)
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

        // Bronze Steam Alloy Smelter has no circuit slot -> MUST reject Circuit #1 recipe!
        ProductionPlan steamPlan = ProductionPlanner.plan(quietClearGlass, 1, stock,
                Collections.singletonList(bronzeSmelter), recipes);
        assertFalse(steamPlan.success, "Bronze Steam singleblock must not accept Circuit #1 recipes!");

        // Electric LV Alloy Smelter supports circuits -> MUST accept!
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

        // 7-input recipe (requires multiblock/9-slot mixer)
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
        // 3-input recipe (fits 6-slot singleblock HV Mixer)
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
