package com.gtnhrts.recipe;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Headless JUnit 5 tests covering fluid synthesis chains, GT5u multiblocks (EBF heat, LCR multi-fluid),
 * Cleanroom enforcement, and automatic GT tool crafting from raw base materials.
 */
class FluidAndMultiblockPlannerTest {

    @Test
    void synthesizesFluidsFromRawMaterialsThroughMultiblockAndSingleblock() {
        ItemKey water = ItemKey.fluid("water", "Water");
        ItemKey oxygen = ItemKey.fluid("oxygen", "Oxygen");
        ItemKey hydrogen = ItemKey.fluid("hydrogen", "Hydrogen");
        ItemKey copper = ItemKey.of("gregtech:ingot_copper", 0, "Copper Ingot");
        ItemKey annealedCopper = ItemKey.of("gregtech:ingot_annealed_copper", 0, "Annealed Copper Ingot");
        ItemKey ufc = ItemKey.of("IC2:itemCellEmpty", 0, "Universal Fluid Cell");
        ItemKey tinPlate = ItemKey.of("gregtech:plate_tin", 0, "Tin Plate");
        ItemKey glass = ItemKey.of("minecraft:glass", 0, "Glass");

        Map<String, List<RecipeStep>> db = new HashMap<>();
        // Electrolyzer / LCR: 1000L Water -> 1000L Oxygen + 2000L Hydrogen (2 fluid outputs -> requires multiblock!)
        db.put(oxygen.canonicalKey(), Collections.singletonList(new RecipeStep(
                "lcr:water_elec", RecipeStep.Kind.GT_MACHINE, "gt.recipe.largechemicalreactor",
                1, -1, 0, false, false, 100,
                Collections.singletonList(IngredientSpec.consumed(water, 1000)),
                Collections.emptyList(), false,
                oxygen, 1000,
                Collections.singletonList(new RecipeStep.ItemAmount(hydrogen, 2000))
        )));
        // EBF: 1x Copper + 1000L Oxygen -> 1x Annealed Copper (requires 1200K EBF)
        db.put(annealedCopper.canonicalKey(), Collections.singletonList(new RecipeStep(
                "ebf:annealed_copper", RecipeStep.Kind.GT_MACHINE, "gt.recipe.blastfurnace",
                2, -1, 1200, false, false, 200,
                Arrays.asList(IngredientSpec.consumed(copper, 1), IngredientSpec.consumed(oxygen, 1000)),
                Collections.emptyList(), false,
                annealedCopper, 1, Collections.emptyList()
        )));
        // Universal Fluid Cell crafting recipe (auto-prepended when fluid stages exist & empty cells < 4!)
        db.put(ufc.canonicalKey(), Collections.singletonList(new RecipeStep(
                "craft:ufc", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1,
                Arrays.asList(IngredientSpec.consumed(tinPlate, 4), IngredientSpec.consumed(glass, 1)),
                Collections.emptyList(), true,
                ufc, 4, Collections.emptyList()
        )));

        IRecipeSource source = key -> db.getOrDefault(key.canonicalKey(), Collections.emptyList());

        WorldStation ebf = WorldStation.gtMultiblock(
                new BlockPos3(0, 64, 0), "gt.recipe.blastfurnace", "Electric Blast Furnace",
                3, 1000, 2701, false, Collections.emptyList(),
                Collections.singletonList(new BlockPos3(1, 64, 0)),
                Collections.singletonList(new BlockPos3(-1, 64, 0)),
                Collections.singletonList(new BlockPos3(0, 64, 1)),
                Collections.singletonList(new BlockPos3(0, 64, -1))
        );
        WorldStation lcr = WorldStation.gtMultiblock(
                new BlockPos3(10, 64, 0), "gt.recipe.largechemicalreactor", "Large Chemical Reactor",
                3, 1169, 0, false, Collections.singletonList("gt.recipe.chemicalreactor"),
                Collections.singletonList(new BlockPos3(11, 64, 0)),
                Collections.singletonList(new BlockPos3(9, 64, 0)),
                Arrays.asList(new BlockPos3(10, 64, 1), new BlockPos3(10, 65, 1)),
                Arrays.asList(new BlockPos3(10, 64, -1), new BlockPos3(10, 65, -1))
        );
        WorldStation craft = WorldStation.craftingStation(new BlockPos3(2, 64, 2), "Crafting Table");

        Map<ItemKey, Integer> stock = new HashMap<>();
        stock.put(copper, 2);
        stock.put(water, 2000);
        stock.put(tinPlate, 16);
        stock.put(glass, 4);

        ProductionPlan plan = ProductionPlanner.plan(
                annealedCopper, 1, true, stock, Arrays.asList(ebf, lcr, craft), source, Collections.emptyMap(), ufc);

        assertTrue(plan.success, "Expected fluid+multiblock plan to succeed: " + plan.summary);
        // Should prepend Universal Fluid Cell crafting, then LCR Water->Oxygen, then EBF Annealed Copper
        assertEquals(3, plan.stages.size(), "Expected 3 stages (UFC -> Oxygen -> Annealed Copper): " + plan.stages);
        assertEquals(ufc, plan.stages.get(0).recipe.primaryOutput);
        assertEquals(oxygen, plan.stages.get(1).recipe.primaryOutput);
        assertEquals(StationType.GT_MULTIBLOCK, plan.stages.get(1).station.type);
        assertEquals(annealedCopper, plan.stages.get(2).recipe.primaryOutput);
        assertEquals(ebf.pos, plan.stages.get(2).station.pos);
        // Verify parallel dependency DAG: UFC(0) is tracked as fluidCellBootstrapStageIndex while Oxygen(1) can start immediately in parallel!
        assertEquals(0, plan.fluidCellBootstrapStageIndex, "UFC stage 0 should be tracked as fluid cell bootstrap");
        assertTrue(plan.stages.get(0).dependsOn.isEmpty(), "Base UFC stage should have no dependencies");
        assertTrue(plan.stages.get(1).dependsOn.isEmpty(), "Fluid-producing Oxygen stage can start immediately in parallel before UFC finishes");
        assertTrue(plan.stages.get(2).dependsOn.contains(1), "Annealed Copper stage should depend on Oxygen stage 1");
    }

    @Test
    void computesIndependentBranchesWithEmptyDependenciesForParallelDispatch() {
        ItemKey iron = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        ItemKey copper = ItemKey.of("gregtech:ingot_copper", 0, "Copper Ingot");
        ItemKey ironPlate = ItemKey.of("gregtech:plate_iron", 0, "Iron Plate");
        ItemKey copperWire = ItemKey.of("gregtech:wire_copper", 0, "Copper Wire");
        ItemKey motor = ItemKey.of("gregtech:motor_lv", 0, "LV Motor");

        Map<String, List<RecipeStep>> db = new HashMap<>();
        db.put(ironPlate.canonicalKey(), Collections.singletonList(new RecipeStep(
                "gt:bender:iron_plate", RecipeStep.Kind.GT_MACHINE, "gt.recipe.metalbender",
                1, 1, 100,
                Arrays.asList(IngredientSpec.consumed(iron, 1), IngredientSpec.circuit(1)),
                Collections.emptyList(), false, ironPlate, 1, Collections.emptyList()
        )));
        db.put(copperWire.canonicalKey(), Collections.singletonList(new RecipeStep(
                "gt:wiremill:copper_wire", RecipeStep.Kind.GT_MACHINE, "gt.recipe.wiremill",
                1, 1, 100,
                Arrays.asList(IngredientSpec.consumed(copper, 1), IngredientSpec.circuit(1)),
                Collections.emptyList(), false, copperWire, 2, Collections.emptyList()
        )));
        db.put(motor.canonicalKey(), Collections.singletonList(new RecipeStep(
                "gt:assembler:motor", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, -1, 100,
                Arrays.asList(IngredientSpec.consumed(ironPlate, 2), IngredientSpec.consumed(copperWire, 4)),
                Collections.emptyList(), false, motor, 1, Collections.emptyList()
        )));
        IRecipeSource source = key -> db.getOrDefault(key.canonicalKey(), Collections.emptyList());

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(0, 64, 0), "gt.recipe.metalbender", "Bender", 1, 1, -1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.wiremill", "Wiremill", 1, 2, -1),
                WorldStation.gtMachine(new BlockPos3(4, 64, 0), "gt.recipe.assembler", "Assembler", 1, 3, -1)
        );
        Map<ItemKey, Integer> stock = new HashMap<>();
        stock.put(iron, 4);
        stock.put(copper, 4);

        ProductionPlan plan = ProductionPlanner.plan(motor, 1, stock, stations, source);
        assertTrue(plan.success, "Expected parallel branch plan to succeed: " + plan.summary);
        assertEquals(3, plan.stages.size());
        // Both Iron Plate (0) and Copper Wire (1) use raw stock only -> BOTH have empty dependsOn and run in parallel!
        assertTrue(plan.stages.get(0).dependsOn.isEmpty(), "Branch 0 should have no dependencies");
        assertTrue(plan.stages.get(1).dependsOn.isEmpty(), "Branch 1 should have no dependencies (parallel with branch 0!)");
        assertTrue(plan.stages.get(2).dependsOn.contains(0) && plan.stages.get(2).dependsOn.contains(1),
                "Final Assembler stage must depend on both parallel branches 0 and 1");
    }

    @Test
    void enforcesEbfHeatAndCleanroomRequirements() {
        ItemKey siliconDust = ItemKey.of("gregtech:dust_silicon", 0, "Silicon Dust");
        ItemKey siliconBoule = ItemKey.of("gregtech:silicon_boule", 0, "Silicon Boule");
        ItemKey circuit = ItemKey.of("gregtech:mainframe", 0, "Mainframe");

        Map<String, List<RecipeStep>> db = new HashMap<>();
        db.put(siliconBoule.canonicalKey(), Collections.singletonList(new RecipeStep(
                "ebf:boule", RecipeStep.Kind.GT_MACHINE, "gt.recipe.blastfurnace",
                2, -1, 1784, false, false, 9000,
                Collections.singletonList(IngredientSpec.consumed(siliconDust, 32)),
                Collections.emptyList(), false,
                siliconBoule, 1, Collections.emptyList()
        )));
        db.put(circuit.canonicalKey(), Collections.singletonList(new RecipeStep(
                "ca:mainframe", RecipeStep.Kind.GT_MACHINE, "gt.recipe.circuitassembler",
                3, -1, 0, true, false, 1600,
                Collections.singletonList(IngredientSpec.consumed(siliconBoule, 1)),
                Collections.emptyList(), false,
                circuit, 1, Collections.emptyList()
        )));
        IRecipeSource source = key -> db.getOrDefault(key.canonicalKey(), Collections.emptyList());

        WorldStation coldEbf = WorldStation.gtMultiblock(
                new BlockPos3(0, 64, 0), "gt.recipe.blastfurnace", "Cold EBF",
                2, 1000, 1500, false, Collections.emptyList(),
                Collections.singletonList(new BlockPos3(1, 64, 0)),
                Collections.singletonList(new BlockPos3(-1, 64, 0)),
                Collections.emptyList(), Collections.emptyList()
        );
        WorldStation hotEbf = WorldStation.gtMultiblock(
                new BlockPos3(0, 64, 0), "gt.recipe.blastfurnace", "Kanthal EBF",
                3, 1000, 2701, false, Collections.emptyList(),
                Collections.singletonList(new BlockPos3(1, 64, 0)),
                Collections.singletonList(new BlockPos3(-1, 64, 0)),
                Collections.emptyList(), Collections.emptyList()
        );
        WorldStation dirtyCA = WorldStation.gtMachine(new BlockPos3(5, 64, 0), "gt.recipe.circuitassembler", "HV CA", 3, 603, -1);
        WorldStation cleanCA = dirtyCA.withCleanroom(true);

        Map<ItemKey, Integer> stock = Collections.singletonMap(siliconDust, 32);

        // Fails with cold EBF + non-cleanroom CA
        ProductionPlan fail1 = ProductionPlanner.plan(circuit, 1, stock, Arrays.asList(coldEbf, cleanCA), source);
        assertFalse(fail1.success, "Cold EBF (<1784K) must not be accepted for Silicon Boule");
        ProductionPlan fail2 = ProductionPlanner.plan(circuit, 1, stock, Arrays.asList(hotEbf, dirtyCA), source);
        assertFalse(fail2.success, "Circuit Assembler outside Cleanroom must not be accepted for Cleanroom recipe");

        // Succeeds with Kanthal EBF + Cleanroom CA
        ProductionPlan ok = ProductionPlanner.plan(circuit, 1, stock, Arrays.asList(hotEbf, cleanCA), source);
        assertTrue(ok.success, "Hot EBF + Cleanroom CA must succeed: " + ok.summary);
        assertEquals(2, ok.stages.size());
    }

    @Test
    void automaticallyCraftsMissingGtToolFromRawIngotsAndReusesIt() {
        ItemKey iron = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        ItemKey stick = ItemKey.of("minecraft:stick", 0, "Stick");
        ItemKey aluRod = ItemKey.of("gregtech:rod_alu", 0, "Aluminium Rod");
        ItemKey wrench = ItemKey.of("gregtech:gt.metatool.01", 16, "Wrench");
        ItemKey frame = ItemKey.of("gregtech:frame_alu", 0, "Aluminium Frame Box");

        Map<String, List<RecipeStep>> db = new HashMap<>();
        db.put(wrench.canonicalKey(), Collections.singletonList(new RecipeStep(
                "craft:iron_wrench", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(iron, 6)),
                Collections.emptyList(), true,
                wrench, 1, Collections.emptyList()
        )));
        db.put(frame.canonicalKey(), Collections.singletonList(new RecipeStep(
                "craft:alu_frame", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1,
                Arrays.asList(IngredientSpec.consumed(aluRod, 8), IngredientSpec.tool(Collections.singletonList(wrench), "Wrench")),
                Collections.emptyList(), true,
                frame, 1, Collections.emptyList()
        )));
        IRecipeSource source = key -> db.getOrDefault(key.canonicalKey(), Collections.emptyList());

        Map<ItemKey, Integer> stock = new HashMap<>();
        stock.put(iron, 6);
        stock.put(stick, 2);
        stock.put(aluRod, 16);

        WorldStation table = WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Crafting Table");
        ProductionPlan plan = ProductionPlanner.plan(frame, 2, stock, Collections.singletonList(table), source);

        assertTrue(plan.success, "Planner should auto-craft missing Wrench from Iron and reuse it for 2x Frame Box: " + plan.summary);
        assertEquals(2, plan.stages.size());
        assertEquals(wrench, plan.stages.get(0).recipe.primaryOutput);
        assertEquals(1, plan.stages.get(0).batches, "Only 1 Wrench should be crafted and reused across all batches");
        assertEquals(frame, plan.stages.get(1).recipe.primaryOutput);
        assertEquals(2, plan.stages.get(1).batches);
    }

    @Test
    void arcFurnaceAllowsRealSynthesisWhileFilteringRecyclingRecipes() {
        // 1. Verify token filter permits real Arc Furnace feedstock (ingots, sand, glass, coal)
        //    and blocks recycling inputs (hulls, gears, armor, tools, pipes, cables, plates) regardless of locale!
        assertFalse(InGameRecipeSource.isUndesirableRecycleInputToken("minecraft:iron_ingot item.ingotingot 铁锭 ingotiron", true));
        assertFalse(InGameRecipeSource.isUndesirableRecycleInputToken("gregtech:gt.metaitem.01 item.gt.metaitem.01.11035 铜锭 ingotcopper", true));
        assertFalse(InGameRecipeSource.isUndesirableRecycleInputToken("minecraft:sand tile.sand 沙子 sand", true));
        assertFalse(InGameRecipeSource.isUndesirableRecycleInputToken("minecraft:glass tile.glass 玻璃 blockglass", true));
        assertFalse(InGameRecipeSource.isUndesirableRecycleInputToken("minecraft:iron_block tile.blockiron 铁块 blockiron", true));

        assertTrue(InGameRecipeSource.isUndesirableRecycleInputToken("gregtech:gt.blockmachines gt.blockmachines.hull.01 lv机器外壳", true));
        assertTrue(InGameRecipeSource.isUndesirableRecycleInputToken("gregtech:gt.metaitem.01 铁齿轮 geargtiron", true));
        assertTrue(InGameRecipeSource.isUndesirableRecycleInputToken("minecraft:iron_chestplate item.chestplateiron 铁胸甲", true));
        assertTrue(InGameRecipeSource.isUndesirableRecycleInputToken("gregtech:gt.metaitem.01 铜导线 wiregt01copper", true));
        assertTrue(InGameRecipeSource.isUndesirableRecycleInputToken("gregtech:gt.metaitem.01 铁板 plateiron", true));
        assertTrue(InGameRecipeSource.isUndesirableRecycleInputToken("minecraft:minecart item.minecart 矿车", true));

        // 2. Verify ProductionPlanner uses non-recycling Arc Furnace synthesis (Iron + Oxygen -> Wrought Iron)
        //    and NEVER picks a recycling recipe (isRecycle = true) over real synthesis!
        ItemKey iron = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        ItemKey oxygen = ItemKey.fluid("oxygen", "Oxygen");
        ItemKey wroughtIron = ItemKey.of("gregtech:ingot_wrought_iron", 0, "Wrought Iron Ingot");
        ItemKey ironHull = ItemKey.of("gregtech:iron_hull", 0, "LV Machine Hull");

        Map<String, List<RecipeStep>> db = new HashMap<>();
        db.put(wroughtIron.canonicalKey(), Arrays.asList(
                // Recycling recipe listed FIRST -> must NOT be chosen!
                new RecipeStep(
                        "gt:arc:recycle_hull", RecipeStep.Kind.GT_MACHINE, "gt.recipe.arcfurnace",
                        1, -1, 0, false, true, 100,
                        Arrays.asList(IngredientSpec.consumed(ironHull, 1), IngredientSpec.consumed(oxygen, 500)),
                        Collections.emptyList(), false,
                        wroughtIron, 8, Collections.emptyList()
                ),
                // Real non-recycling Arc Furnace synthesis: 1 Iron Ingot + 56L Oxygen -> 1 Wrought Iron Ingot
                new RecipeStep(
                        "gt:arc:wrought_iron", RecipeStep.Kind.GT_MACHINE, "gt.recipe.arcfurnace",
                        1, -1, 0, false, false, 56,
                        Arrays.asList(IngredientSpec.consumed(iron, 1), IngredientSpec.consumed(oxygen, 56)),
                        Collections.emptyList(), false,
                        wroughtIron, 1, Collections.emptyList()
                )
        ));
        IRecipeSource source = key -> db.getOrDefault(key.canonicalKey(), Collections.emptyList());

        Map<ItemKey, Integer> stock = new HashMap<>();
        stock.put(iron, 4);
        stock.put(oxygen, 1000);
        stock.put(ironHull, 2); // Even when hull is in stock, must prefer real synthesis over recycling!

        WorldStation arcFurnace = WorldStation.gtMachine(
                new BlockPos3(3, 64, 0), "gt.recipe.arcfurnace", "LV Arc Furnace", 1, 561, -1);

        ProductionPlan plan = ProductionPlanner.plan(wroughtIron, 4, stock, Collections.singletonList(arcFurnace), source);
        assertTrue(plan.success, "Arc Furnace non-recycling Wrought Iron plan should succeed: " + plan.summary);
        assertEquals(1, plan.stages.size());
        assertEquals("gt:arc:wrought_iron", plan.stages.get(0).recipe.recipeId,
                "Must pick non-recycling Arc Furnace synthesis instead of recycling recipe");
        assertEquals(4, plan.stages.get(0).batches);
    }

    @Test
    void bug103GeneralOrePrefixRecycleClassifierAndWildcardTags() {
        // Fabricated GT OrePrefixes are ALWAYS blocked from recycling across all mods & languages
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("plate"));
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("plateDouble"));
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("gearGt"));
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("wireFine"));
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("cableGt01"));
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("pipeMedium"));
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("itemCasing"));
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("circuit"));
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("toolHeadHammer"));
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("frameGt"));

        // Raw/natural/mineral/building prefixes are ALWAYS allowed for forward crushing (even if GT tagged RECYCLE!)
        assertTrue(InGameRecipeSource.isRawOrNaturalPrefix("ore"));
        assertTrue(InGameRecipeSource.isRawOrNaturalPrefix("crushed"));
        assertTrue(InGameRecipeSource.isRawOrNaturalPrefix("dust"));
        assertTrue(InGameRecipeSource.isRawOrNaturalPrefix("ingot"));
        assertTrue(InGameRecipeSource.isRawOrNaturalPrefix("ingotBrick"));
        assertTrue(InGameRecipeSource.isRawOrNaturalPrefix("gem"));
        assertTrue(InGameRecipeSource.isRawOrNaturalPrefix("blockGlass"));
        assertTrue(InGameRecipeSource.isRawOrNaturalPrefix("plankWood"));
        assertTrue(InGameRecipeSource.isRawOrNaturalPrefix("stoneSmooth"));
        assertTrue(InGameRecipeSource.isRawOrNaturalPrefix("cropWheat"));
        assertFalse(InGameRecipeSource.isRawOrNaturalPrefix("plateIron"));
        assertFalse(InGameRecipeSource.isRawOrNaturalPrefix("gearGtSteel"));
        assertFalse(InGameRecipeSource.isRawOrNaturalPrefix("circuitBasic"));

        // Fallback stem classifier covers modded bricks/stone/glass/wood while rejecting machines/casings/meta>=17000
        assertTrue(InGameRecipeSource.isLegitForwardCrushInput("minecraft:brick", 0));
        assertTrue(InGameRecipeSource.isLegitForwardCrushInput("TConstruct:materials", 2) == false); // checked via OreDict ingotBrickSeared
        assertTrue(InGameRecipeSource.isLegitForwardCrushInput("Railcraft:brick.abyssal", 0));
        assertTrue(InGameRecipeSource.isLegitForwardCrushInput("gregtech:gt.metaitem.01", 11035)); // Copper Ingot
        assertFalse(InGameRecipeSource.isLegitForwardCrushInput("gregtech:gt.metaitem.01", 17035)); // Copper Plate
        assertFalse(InGameRecipeSource.isLegitForwardCrushInput("gregtech:gt.blockmachines", 321));
        // Bug #109: Custom crystal meta >= 32000 (e.g. GaAs Crystal 32190) must NOT be blocked by the 17000..31999 part band,
        // while fabricated meta >= 32000 components (Electric Motor, Piston, Circuit, Mold) stay blocked by tokens!
        assertFalse(InGameRecipeSource.isUndesirableGtRecycleInput("gregtech:gt.metaitem.03", 32190,
                "gregtech:gt.metaitem.03 gt.metaitem.03.32190 砷化镓晶体", false));
        assertTrue(InGameRecipeSource.isUndesirableGtRecycleInput("gregtech:gt.metaitem.01", 32600,
                "gregtech:gt.metaitem.01 gt.metaitem.01.32600 电动马达（lv）", false));
        assertTrue(InGameRecipeSource.isUndesirableGtRecycleInput("gregtech:gt.metaitem.01", 17035,
                "gregtech:gt.metaitem.01 gt.metaitem.01.17035 铜板", false));

        // Bug #113 / #123: Plain GTRecipe OreDict fallback ONLY expands dreamcraft:Circuit* placeholders & craftingLens*,
        // NEVER concrete circuit items (e.g. Good Integrated Circuit inside Circuit Assembler!) or cross-material unions!
        assertTrue(InGameRecipeSource.isGtOreExpandableInput("dreamcraft:CircuitLV", Collections.emptyList()));
        assertFalse(InGameRecipeSource.isGtOreExpandableInput("gregtech:gt.metaitem.03", Collections.singletonList("circuitGood")));
        assertTrue(InGameRecipeSource.isGtOreExpandableInput("gregtech:gt.metaitem.01", Collections.singletonList("craftingLensWhite")));
        assertFalse(InGameRecipeSource.isGtOreExpandableInput("gregtech:gt.metaitem.01", Collections.singletonList("ingotAnyRubber")));
        assertFalse(InGameRecipeSource.isGtOreExpandableInput("gregtech:gt.metaitem.01", Collections.singletonList("plateAnyRubber")));
        assertFalse(InGameRecipeSource.isGtOreExpandableInput("minecraft:planks", Collections.singletonList("plankWood")));
    }

    @Test
    void bug106And107FreeWaterYieldAndChancedRetryMath() {
        // Bug #106: Free infinite Water (1000mB) must have lower yield cost than 200mB Distilled Water
        ItemKey crushed = ItemKey.of("gregtech:crushed_zinc", 0, "Crushed Zinc");
        ItemKey washed = ItemKey.of("gregtech:washed_zinc", 0, "Purified Zinc");
        ItemKey water = ItemKey.fluid("water", "Water");
        ItemKey distilled = ItemKey.fluid("ic2distilledwater", "Distilled Water");
        RecipeStep washWater = new RecipeStep("wash:water", RecipeStep.Kind.GT_MACHINE, "gt.recipe.orewasher",
                1, -1, 0, false, false, 10000, 0, 0, 400,
                Arrays.asList(IngredientSpec.consumed(crushed, 1), IngredientSpec.consumed(water, 1000)),
                Collections.emptyList(), false, washed, 1, Collections.emptyList());
        RecipeStep washDist = new RecipeStep("wash:dist", RecipeStep.Kind.GT_MACHINE, "gt.recipe.orewasher",
                1, -1, 0, false, false, 10000, 0, 0, 200,
                Arrays.asList(IngredientSpec.consumed(crushed, 1), IngredientSpec.consumed(distilled, 200)),
                Collections.emptyList(), false, washed, 1, Collections.emptyList());
        assertTrue(washWater.consumedInputsPerOutput() < washDist.consumedInputsPerOutput(),
                "1000mB free Water must not be penalized more than 200mB Distilled Water");

        // Bug #107: Chanced retry batches scale cleanly with outputChance & missing deficit and cap at 32
        int retry10 = ProductionPlan.computeChancedRetryBatches(1, 1, 1000);
        int retry33 = ProductionPlan.computeChancedRetryBatches(1, 1, 3333);
        int retry70 = ProductionPlan.computeChancedRetryBatches(1, 1, 7000);
        assertEquals(14, retry10);
        assertEquals(5, retry33);
        assertEquals(3, retry70);
        assertEquals(32, ProductionPlan.computeChancedRetryBatches(10, 1, 1000));

        // Bug #107: scaleStageInputsForBatches preserves selected alternative keys & scales proportionally
        Map<ItemKey, Integer> origInputs = new java.util.LinkedHashMap<>();
        origInputs.put(crushed, 16);
        origInputs.put(water, 16000);
        ProductionPlan.PlannedStage stage = new ProductionPlan.PlannedStage(
                0, washWater, null, 16, 1, origInputs, Collections.emptyList(), Collections.emptySet());
        Map<ItemKey, Integer> retryInputs = ProductionPlan.scaleStageInputsForBatches(stage, 5);
        assertEquals(5, retryInputs.get(crushed));
        assertEquals(5000, retryInputs.get(water));
    }

    @Test
    void lcrSupportsOnlyLargeChemicalReactorFluidRecipesAndRejectsSingleblockCellRecipes() {
        ItemKey so3Cell = ItemKey.of("gregtech:gt.metaitem.01#fluid=sulfurtrioxide", 30652, "SO3 Cell");
        ItemKey so3Fluid = ItemKey.fluid("sulfurtrioxide", "SO3");
        ItemKey water = ItemKey.fluid("water", "Water");
        ItemKey h2so4 = ItemKey.fluid("sulfuricacid", "Sulfuric Acid");

        RecipeStep singleblockCellRecipe = new RecipeStep("cr:cell", RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.chemicalreactor", 0, 1, 0, false, false, 10000, 0, 0, 40,
                Arrays.asList(IngredientSpec.consumed(so3Cell, 1), IngredientSpec.consumed(water, 1000)),
                Collections.emptyList(), false, h2so4, 1000, Collections.emptyList());
        RecipeStep lcrFluidRecipe = new RecipeStep("lcr:fluid", RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.largechemicalreactor", 0, 1, 0, false, false, 10000, 0, 0, 40,
                Arrays.asList(IngredientSpec.consumed(so3Fluid, 1000), IngredientSpec.consumed(water, 1000)),
                Collections.emptyList(), false, h2so4, 1000, Collections.emptyList());

        IRecipeSource src = key -> key.matches(h2so4)
                ? Arrays.asList(singleblockCellRecipe, lcrFluidRecipe)
                : Collections.emptyList();

        WorldStation lcr = WorldStation.gtMultiblock(
                new BlockPos3(0, 4, 0), "gt.recipe.largechemicalreactor", "Large Chemical Reactor",
                4, 1169, 0, false, Collections.singletonList("gt:in_slots=16"),
                Collections.singletonList(new BlockPos3(1, 4, 0)),
                Collections.singletonList(new BlockPos3(-1, 4, 0)),
                Arrays.asList(new BlockPos3(0, 4, 1), new BlockPos3(0, 5, 1)),
                Arrays.asList(new BlockPos3(0, 4, -1), new BlockPos3(0, 5, -1))
        );
        assertFalse(lcr.supportsMachine("gt.recipe.chemicalreactor", 0, 0, false),
                "LCR must NOT claim to run singleblock cell-based gt.recipe.chemicalreactor recipes!");
        assertTrue(lcr.supportsMachine("gt.recipe.largechemicalreactor", 0, 0, false));

        Map<ItemKey, Integer> stock = new HashMap<>();
        stock.put(so3Cell, 10);
        stock.put(so3Fluid, 10000);
        stock.put(water, 10000);

        ProductionPlan plan = ProductionPlanner.plan(
                h2so4, 1000, true, stock, Collections.singletonList(lcr), src, Collections.emptyMap(), null);
        assertTrue(plan.success, "LCR should plan Sulfuric Acid using native fluid-only LCR recipe: " + plan.summary);
        assertEquals(1, plan.stages.size());
        assertEquals("gt.recipe.largechemicalreactor", plan.stages.get(0).recipe.machineId);
    }
}
