package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

/** 模拟 GTNH 中没有 RECYCLE 标记的拆解配方，覆盖自动执行和失败预览两个入口。 */
class RecipeDirectionTest {
    private static final ItemKey STEEL = gt(11305, "ingotSteel");
    private static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot");
    private static final ItemKey COAL = ItemKey.of("minecraft:coal");
    private static final ItemKey PLASTIC = ItemKey.fluid("molten.plastic");
    private static final ItemKey ETHYLENE = ItemKey.fluid("ethylene");
    private static final ItemKey OIL = ItemKey.fluid("oil");
    private static final ItemKey BOARD = ItemKey.of("IC2:itemPartCircuit");
    private static final ItemKey SENSOR = ItemKey.of("gregtech:gt.sensorcard");
    private static final String BLAST = "gt.recipe.primitiveblastfurnace";
    private static final String REACTOR = "gt.recipe.chemicalreactor";
    private static final String EXTRACT = "gt.recipe.fluidextractor";
    private static final String ASSEMBLER = "gt.recipe.assembler";
    private final Map<ItemKey, List<RecipeStep>> recipes = new LinkedHashMap<>();
    private final List<WorldStation> stations = new ArrayList<>(List.of(
            WorldStation.vanillaFurnace(new BlockPos3(0, 64, 0))));
    private ReachabilityMap materials;
    private final RefillRoutes refills = new RefillRoutes();
    private final IRecipeSource source = new IRecipeSource() {
        @Override
        public List<RecipeStep> findRecipesProducing(ItemKey item) {
            return recipes.getOrDefault(item, List.of());
        }

        @Override
        public RefillRoutes refillRoutes() {
            return refills;
        }

        @Override
        public ReachabilityMap computeMaterialReachability(Map<ItemKey, Integer> stock, List<WorldStation> machines) {
            return materials;
        }
    };

    @BeforeAll
    static void initializeStackLookup() {
        ProductionPlanner.estimateMaxStackSize(IRON);
    }

    private static ItemKey gt(int meta, String... tags) {
        return new ItemKey("gregtech:gt.metaitem.01", meta, "GT #" + meta, Set.of(tags));
    }

    private void install(String... machines) {
        for (String machine : machines) {
            stations.add(WorldStation.gtMachine(new BlockPos3(stations.size(), 64, 0), machine, machine, 1, 1, -1));
        }
    }

    private RecipeStep add(String machine, ItemKey output, int count, IngredientSpec... inputs) {
        RecipeStep.Kind kind = machine.equals("vanilla:furnace") ? RecipeStep.Kind.SMELTING : RecipeStep.Kind.GT_MACHINE;
        List<RecipeStep> options = recipes.computeIfAbsent(output, ignored -> new ArrayList<>());
        RecipeStep recipe = new RecipeStep(machine + "-" + output.canonicalKey() + "-" + options.size(),
                kind, machine, kind == RecipeStep.Kind.SMELTING ? 0 : 1, -1, 20,
                Arrays.asList(inputs), List.of(), false, output, count, List.of());
        options.add(recipe);
        return recipe;
    }

    private ProductionPlan plan(ItemKey target, int quantity, Map<ItemKey, Integer> stock) {
        return ProductionPlanner.plan(target, quantity, true, stock, stations, source, Map.of());
    }

    private void checkGap(ItemKey target, int quantity, Map<ItemKey, Integer> stock, ItemKey item, int amount) {
        ProductionPlan blocked = plan(target, quantity, stock);
        assertFalse(blocked.success);
        assertTrue(blocked.stages.isEmpty());
        assertFalse(blocked.rootTree.hasUnverifiedBranch, blocked.routeDiagnosticNote);
        assertEquals(1, blocked.missing.size(), blocked.summary);
        assertFalse(blocked.missing.get(0).stationMissing);
        assertEquals(item, blocked.missing.get(0).item);
        assertEquals(amount, blocked.missing.get(0).missingCount);
        Map<ItemKey, Integer> supplied = new LinkedHashMap<>(stock);
        supplied.merge(item, amount, Integer::sum);
        ProductionPlan ready = plan(target, quantity, supplied);
        assertTrue(ready.success, ready.summary);
    }

    @Test
    void steelUsesIronAndFuelAndReportsAMissingFurnaceWithoutInventingStorageBlocks() {
        String solidifier = "gt.recipe.fluidsolidifier";
        install(EXTRACT, solidifier);
        ItemKey liquid = ItemKey.fluid("molten.steel");
        ItemKey block = gt(1, "blockSteel");
        ItemKey nugget = gt(9305, "nuggetSteel");
        add(solidifier, STEEL, 1, consumed(liquid, 144));
        add(EXTRACT, liquid, 1296, consumed(block, 1));
        add("vanilla:furnace", STEEL, 1, consumed(gt(32101), 1));
        add("vanilla:furnace", nugget, 9, consumed(gt(2, "barsSteel"), 1));
        add("gt.recipe.alloysmelter", STEEL, 1, consumed(nugget, 9));
        install("gt.recipe.alloysmelter");
        RecipeStep steel = add(BLAST, STEEL, 1, consumed(IRON, 1), consumed(COAL, 4));
        ProductionPlan noFurnace = plan(STEEL, 8, Map.of(IRON, 8));
        assertSame(steel, noFurnace.rootTree.recipe);
        assertTrue(noFurnace.rootTree.isStationMissing());
        assertTrue(noFurnace.missing.stream().anyMatch(m -> m.stationMissing && BLAST.equals(m.machineId)),
                "station gap must carry the machine id so the UI can offer a build shortcut: " + noFurnace.missing);
        install(BLAST);
        checkGap(STEEL, 8, Map.of(IRON, 8, COAL, 3), COAL, 29);
        assertTrue(plan(STEEL, 8, Map.of(liquid, 1152)).success);
        assertTrue(plan(liquid, 1152, Map.of(block, 1)).success);
    }

    @Test
    void polyethyleneStartsAtChemicalFeedstocksEvenWhenFuelCansAreInStorage() {
        ItemKey bar = gt(11874, "ingotPlastic");
        ItemKey cell = ItemKey.of("example:oxygen_cell");
        install(EXTRACT);
        add("vanilla:furnace", bar, 1, consumed(gt(32400), 1));
        add("vanilla:furnace", bar, 1, consumed(gt(32401), 1));
        add(EXTRACT, PLASTIC, 144, consumed(bar, 1));
        RecipeStep polymerize = add(REACTOR, PLASTIC, 216, consumed(ETHYLENE, 144), consumed(cell, 1));
        add(REACTOR, ETHYLENE, 288, consumed(OIL, 500));
        Map<ItemKey, Integer> stock = Map.of(gt(32401), 2, cell, 2, OIL, 150);
        ProductionPlan missingMachine = plan(PLASTIC, 288, stock);
        assertSame(polymerize, missingMachine.rootTree.recipe);
        assertTrue(missingMachine.rootTree.isStationMissing());
        install(REACTOR);
        checkGap(PLASTIC, 288, stock, OIL, 350);
        assertTrue(plan(PLASTIC, 288, Map.of(bar, 2)).success);
    }

    @Test
    void configuredCardsCannotBeDismantledEvenByAnOldPin() {
        install(ASSEMBLER);
        RecipeStep disassemble = add(ASSEMBLER, BOARD, 2, consumed(SENSOR, 1), IngredientSpec.circuit(1));
        add(ASSEMBLER, BOARD, 2, consumed(ItemKey.of("IC2NuclearControl:CardAppeng"), 1));
        add(ASSEMBLER, BOARD, 1, IngredientSpec.consumedAny(List.of(
                ItemKey.of("gregtech:gt.integrated_circuit", 32767),
                ItemKey.of("gregtech:gt.integrated_circuit")), 1, "program"));
        ItemKey resistor = ItemKey.of("example:resistor");
        ItemKey tube = ItemKey.of("example:tube");
        add(ASSEMBLER, BOARD, 1, consumed(resistor, 2), consumed(tube, 2));
        Map<ItemKey, Integer> stock = Map.of(SENSOR, 1, resistor, 4);
        checkGap(BOARD, 2, stock, tube, 4);
        List<RecipeStep> choices = ProductionPlanner.recipeChoiceCandidates(BOARD, 2, stock, stations, source, null);
        assertEquals(List.of(recipes.get(BOARD).get(3)), choices);
        Map<String, String> pin = Map.of(BOARD.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(disassemble));
        ProductionPlan manual = ProductionPlanner.plan(BOARD, 2, true, stock, stations, source, pin);
        assertFalse(manual.success);
        assertNull(manual.rootTree.recipe);
        assertTrue(manual.stages.isEmpty());
    }

    @Test
    void unknownUnobtainablePartsLoseToRealOreEvenIfTheyLookCheaper() {
        install(ASSEMBLER);
        ItemKey part = ItemKey.of("example:part");
        ItemKey ore = gt(101, "rawOreCopper");
        for (int i = 0; i < 25; i++) add(ASSEMBLER, part, 1, consumed(ItemKey.of("example:opaque", i), 1));
        add(ASSEMBLER, part, 1, consumed(ore, 4));
        materials = new ReachabilityMap(Map.of(ore.canonicalKey(), 0, part.canonicalKey(), 1), Map.of());
        checkGap(part, 2, Map.of(), ore, 8);
        assertTrue(plan(part, 1, Map.of(ItemKey.of("example:opaque", 1), 1)).success);
    }

    private static boolean filtered(RecipeStep recipe) {
        return RecipeDirection.productionRecipes(List.of(recipe)).isEmpty();
    }

    @Test
    void forwardSmeltingAcceptsLowGradeOreAndTinyDustButNotMetalParts() {
        ItemKey nugget = gt(9305, "nuggetSteel");
        for (ItemKey metal : List.of(gt(20, "toolHeadSawSteel"), gt(21, "springSmallSteel"),
                gt(22, "ringSteel"), gt(23, "gearGtSteel"), ItemKey.of("dreamcraft:SteelBars"))) {
            assertTrue(filtered(add("vanilla:furnace", nugget, 2, consumed(metal, 1))));
        }
        for (ItemKey raw : List.of(gt(24, "dustTinySteel"), ItemKey.of("Railcraft:ore", 7),
                ItemKey.of("IC2:itemUran235small"), gt(25, "crushedIron"))) {
            assertFalse(filtered(add("vanilla:furnace", nugget, 1, consumed(raw, 1))));
        }
        assertFalse(filtered(add(ASSEMBLER, BOARD, 1,
                consumed(ItemKey.of("example:cardboard"), 1))));
    }

    @Test
    void anOreDictionaryAliasCannotCloseTheLoopThroughNuggets() {
        String alloy = "gt.recipe.alloysmelter";
        install(alloy);
        ItemKey refined = new ItemKey("IC2:itemIngot", 3, "Refined Iron", Set.of("ingotSteel"));
        ItemKey nugget = gt(9305, "nuggetSteel");
        add(alloy, STEEL, 1, consumed(nugget, 9));
        add(alloy, nugget, 9, consumed(refined, 1));
        RecipeStep smelt = add(BLAST, STEEL, 1, consumed(IRON, 1), consumed(COAL, 4));
        // 可达图忽略数量，少量零件就可能令回收路线看似可达。
        materials = new ReachabilityMap(Map.of(nugget.canonicalKey(), 2, STEEL.canonicalKey(), 3,
                IRON.canonicalKey(), 0, COAL.canonicalKey(), 0), Map.of());
        ProductionPlan plan = plan(STEEL, 4, Map.of(IRON, 4, COAL, 16));
        assertSame(smelt, plan.rootTree.recipe);
        assertTrue(plan.rootTree.isStationMissing());
        assertTrue(plan(STEEL, 1, Map.of(refined, 1)).success);
    }

    @Test
    void genericTagsDoNotBlockSmeltingIronNuggetsIntoCastIron() {
        ItemKey iron = gt(9032, "nuggetIron", "nuggetAnyIron");
        ItemKey cast = gt(9304, "nuggetCastIron", "nuggetAnyIron");
        ItemKey ore = gt(5032, "rawOreIron");
        add("vanilla:furnace", cast, 1, consumed(iron, 1));
        add("vanilla:furnace", iron, 2, consumed(ore, 1));
        checkGap(cast, 4, Map.of(), ore, 2);
    }

    @Test
    void prefersCommonOresAndKeepsRareOnesWhenTheyAreTheOnlySource() {
        ItemKey common = gt(100, "rawOreSulfur");
        ItemKey rare = gt(101, "rawOreSulfurDioxide");
        ItemKey sulfur = gt(102, "dustSulfur");
        materials = new ReachabilityMap(Map.of(common.canonicalKey(), 0, sulfur.canonicalKey(), 1), Map.of());
        add("vanilla:furnace", sulfur, 1, consumed(rare, 1));
        checkGap(sulfur, 1, Map.of(), rare, 1);
        add("vanilla:furnace", sulfur, 1, consumed(common, 2));
        checkGap(sulfur, 1, Map.of(), common, 2);
        assertTrue(plan(sulfur, 1, Map.of(rare, 1)).success);
    }

    @Test
    void replenishmentRechecksStockMachinesRecipesAndPlayerChoices() {
        install(BLAST);
        RecipeStep fromIron = add(BLAST, STEEL, 1, consumed(IRON, 1), consumed(COAL, 4));
        Map<ItemKey, Integer> partial = Map.of(COAL, 2, IRON, 2);
        Map<ItemKey, Integer> full = Map.of(COAL, 8, IRON, 2);
        assertFalse(plan(STEEL, 2, partial).success);
        assertNull(refills.lookup(STEEL, 2, Map.of(), partial, stations));
        assertNull(refills.lookup(STEEL, 1, Map.of(), full, stations));
        assertNotNull(refills.lookup(STEEL, 2, Map.of(), full, stations));
        // 玩家补料前禁用了这条配方，即使补齐原料也不能沿用已缓存的工序。
        IRecipeSource disabled = DisabledRecipes.EMPTY.disable(fromIron).applyTo(source);
        assertSame(refills, disabled.refillRoutes());
        assertFalse(ProductionPlanner.plan(STEEL, 2, true, full, stations, disabled, Map.of()).success);
        assertTrue(plan(STEEL, 2, full).success);
        install("gt.recipe.blastfurnace");
        assertNull(refills.lookup(STEEL, 2, Map.of(), full, stations));
        assertFalse(plan(STEEL, 2, Map.of(COAL, 8)).success);
        assertSame(fromIron, plan(STEEL, 2, full).rootTree.recipe);
        RecipeStep second = add("vanilla:furnace", STEEL, 2, consumed(IRON, 2));
        Map<String, String> pin = Map.of(STEEL.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(second));
        assertNull(refills.lookup(STEEL, 2, pin, full, stations));
        assertSame(second, ProductionPlanner.plan(STEEL, 2, true, full, stations, source, pin).rootTree.recipe);
        stations.removeIf(machine -> BLAST.equals(machine.displayName));
        assertSame(second, plan(STEEL, 2, full).rootTree.recipe);
        recipes.get(STEEL).clear();
        assertFalse(plan(STEEL, 2, full).success);
    }

    @Test
    void chemicalPlantWithObtainableFeedstocksBeatsAnUntraceableByproduct() {
        String large = "gt.recipe.largechemicalreactor";
        ItemKey gas = ItemKey.fluid("ammonia");
        ItemKey nitrogen = ItemKey.fluid("nitrogen");
        ItemKey hydrogen = ItemKey.fluid("hydrogen");
        ItemKey residue = ItemKey.of("example:unobtainable_residue");
        install(REACTOR);
        add(REACTOR, gas, 1000, consumed(residue, 1));
        RecipeStep forward = add(large, gas, 1000, consumed(nitrogen, 1000), consumed(hydrogen, 3000));
        materials = new ReachabilityMap(Map.of(nitrogen.canonicalKey(), 0, hydrogen.canonicalKey(), 0), Map.of());
        Map<ItemKey, Integer> stock = Map.of(nitrogen, 1000, hydrogen, 3000);
        ProductionPlan plan = plan(gas, 1000, stock);
        assertSame(forward, plan.rootTree.recipe);
        assertTrue(plan.rootTree.isStationMissing());
        assertTrue(plan(gas, 1000, Map.of(residue, 1)).success);
    }

    @Test
    void followsTheChemicalSourceBehindSolidPlasticInsteadOfRepackingItsPowder() {
        String solidifier = "gt.recipe.fluidsolidifier";
        ItemKey powder = gt(2874, "dustPlastic");
        ItemKey bar = gt(11874, "ingotPlastic");
        install(solidifier, REACTOR, "gt.recipe.macerator");
        add("vanilla:furnace", bar, 1, consumed(powder, 1));
        add("gt.recipe.macerator", powder, 1, consumed(bar, 1));
        add(solidifier, bar, 1, consumed(PLASTIC, 144));
        add(REACTOR, PLASTIC, 288, consumed(ETHYLENE, 144));
        add(REACTOR, ETHYLENE, 288, consumed(OIL, 500));
        materials = new ReachabilityMap(Map.of(OIL.canonicalKey(), 0, ETHYLENE.canonicalKey(), 1,
                PLASTIC.canonicalKey(), 2, bar.canonicalKey(), 3, powder.canonicalKey(), 4), Map.of());
        checkGap(bar, 4, Map.of(), OIL, 500);
    }

    @Test
    void guaranteedGraphiteSurvivesManyFasterDiamondByproducts() {
        String mill = "gt.recipe.macerator";
        install(mill);
        ItemKey graphite = gt(2865, "dustGraphite");
        ItemKey graphiteOre = gt(5865, "rawOreGraphite");
        ItemKey crushed = gt(7865, "crushedGraphite");
        ItemKey diamond = gt(5500, "rawOreDiamond");
        for (int index = 0; index < 18; index++) {
            RecipeStep bonus = new RecipeStep("wash" + index, RecipeStep.Kind.GT_MACHINE, mill, 1, -1,
                    0, false, false, 1111, 0, 1, 10, List.of(consumed(diamond, 1)), List.of(), false,
                    graphite, 1, List.of());
            recipes.computeIfAbsent(graphite, ignored -> new ArrayList<>()).add(bonus);
        }
        add(mill, graphite, 1, consumed(crushed, 1));
        add(mill, crushed, 1, consumed(graphiteOre, 1));
        materials = new ReachabilityMap(Map.of(diamond.canonicalKey(), 0, graphiteOre.canonicalKey(), 0,
                crushed.canonicalKey(), 1, graphite.canonicalKey(), 1), Map.of());
        checkGap(graphite, 1, Map.of(), graphiteOre, 1);
    }

    @Test
    void toolShardsCannotServeAsPrimaryMetalFeedstock() {
        String alloy = "gt.recipe.alloysmelter";
        ItemKey shard = ItemKey.of("TGregworks:tGregToolPartChunk", 1515);
        ItemKey platinum = gt(11085, "ingotPlatinum");
        RecipeStep remelt = add(alloy, platinum, 1, consumed(shard, 2),
                IngredientSpec.nonConsumedCatalyst(gt(32306)));
        assertTrue(filtered(remelt));
    }

    @Test
    void electrolysisOfWaterIsConsideredBeforeUnrelatedCompoundBreakdown() {
        String electrolyzer = "gt.recipe.electrolyzer";
        install(electrolyzer);
        ItemKey oxygen = ItemKey.fluid("oxygen");
        ItemKey water = ItemKey.fluid("water");
        ItemKey cell = gt(52, "cellEmpty");
        Map<String, Integer> depths = new LinkedHashMap<>();
        for (int i = 1; i <= 20; i++) {
            ItemKey compound = gt(i, "dustSynthetic" + i);
            add(electrolyzer, oxygen, 1000, consumed(compound, 2));
            depths.put(compound.canonicalKey(), 1);
        }
        add(electrolyzer, oxygen, 1000, consumed(cell, 1), consumed(water, 1000));
        depths.put(water.canonicalKey(), 0);
        depths.put(cell.canonicalKey(), 0);
        depths.put(oxygen.canonicalKey(), 1);
        materials = new ReachabilityMap(depths, Map.of());
        checkGap(oxygen, 1000, Map.of(cell, 1), water, 1000);
    }

    @Test
    void missingReactorCannotBeDisplacedByAHighVoltageShortcut() {
        ItemKey additive = ItemKey.of("example:additive");
        RecipeStep low = add(REACTOR, PLASTIC, 288, consumed(ETHYLENE, 144));
        add("gt.recipe.distillery", ETHYLENE, 144, consumed(OIL, 1000));
        RecipeStep high = new RecipeStep("quantum", RecipeStep.Kind.GT_MACHINE, "gt.recipe.quantumforcesmelter",
                7, -1, 20, List.of(consumed(additive, 1)), List.of(), false, PLASTIC, 288, List.of());
        recipes.get(PLASTIC).add(0, high);
        Map<ItemKey, Integer> stock = Map.of(additive, 1, OIL, 1000);
        ProductionPlan plan = plan(PLASTIC, 288, stock);
        assertSame(low, plan.rootTree.recipe);
        assertTrue(plan.rootTree.isStationMissing());
        Map<String, String> pin = Map.of(PLASTIC.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(high));
        ProductionPlan manual = ProductionPlanner.plan(PLASTIC, 288, true, stock, stations, source, pin);
        assertSame(high, manual.rootTree.recipe);
    }

    @Test
    void realProcessingOfBlocksAndCatalystsIsNotStorageUnpacking() {
        ItemKey brick = ItemKey.of("example:brick");
        ItemKey block = gt(26, "blockClay");
        ItemKey tool = ItemKey.of("example:hammer");
        String cutter = "gt.recipe.cutter";
        install(cutter);
        RecipeStep cut = add(cutter, brick, 4, IngredientSpec.nonConsumedCatalyst(tool), consumed(block, 1));
        assertFalse(RecipeDirection.unpacksStorage(cut));
        checkGap(brick, 7, Map.of(tool, 1), block, 2);
    }
}
