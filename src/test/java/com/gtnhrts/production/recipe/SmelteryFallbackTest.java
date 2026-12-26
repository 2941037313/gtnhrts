package com.gtnhrts.production.recipe;

import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

/** 铁锭既能烧制也能浇铸。故意让浇铸在配方表里更快、熔化产率更高。 */
class SmelteryFallbackTest {
    private static final ItemKey IRON = new ItemKey("minecraft:iron_ingot", 0, "铁锭", Set.of("ingotIron"));
    private static final ItemKey DUST = new ItemKey("gregtech:gt.metaitem.01", 2032, "铁粉", Set.of("dustIron"));
    private static final ItemKey ORE = new ItemKey("gregtech:gt.metaitem.03", 5032, "粗铁矿石", Set.of("rawOreIron"));
    private static final ItemKey METAL = ItemKey.smelteryFluid("iron.molten", "熔融铁");
    private static final ItemKey MOLD = ItemKey.of("TConstruct:metalPattern", 0, "锭铸模");
    private static final BlockPos3 CONTROLLER = new BlockPos3(0, 64, 0);
    private static final BlockPos3 TABLE = new BlockPos3(1, 64, 0);
    private static final WorldStation FURNACE = WorldStation.vanillaFurnace(new BlockPos3(4, 64, 0));
    private final List<WorldStation> stations = new ArrayList<>(List.of(
            WorldStation.ticSmeltery(CONTROLLER), WorldStation.ticCastingTable(TABLE, CONTROLLER, TABLE.up()), FURNACE));
    private final Map<ItemKey, List<RecipeStep>> recipes = new LinkedHashMap<>();
    private final RefillRoutes refills = new RefillRoutes();
    private final IRecipeSource source = new IRecipeSource() {
        @Override
        public List<RecipeStep> findRecipesProducing(ItemKey target) {
            return recipes.getOrDefault(target, List.of());
        }

        @Override
        public RefillRoutes refillRoutes() {
            return refills;
        }
    };
    private final RecipeStep cast = add(RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table",
            IRON, 1, consumed(METAL, 144), IngredientSpec.nonConsumedCatalyst(MOLD));
    private final RecipeStep furnace = add(RecipeStep.Kind.SMELTING, "vanilla:furnace", IRON, 1, consumed(DUST, 1));

    @BeforeAll
    static void initializeStackLookup() {
        ProductionPlanner.estimateMaxStackSize(IRON);
    }

    private RecipeStep add(RecipeStep.Kind kind, String machine, ItemKey target, int amount, IngredientSpec... inputs) {
        RecipeStep step = new RecipeStep(machine + ":" + target.canonicalKey(), kind, machine,
                0, -1, kind == RecipeStep.Kind.SMELTING ? 200 : 20, List.of(inputs), List.of(), false,
                target, amount, List.of());
        recipes.computeIfAbsent(target, ignored -> new ArrayList<>()).add(step);
        return step;
    }

    @Test
    void installedIngotCastIsReusedAtItsOwnTableWithoutPlanningASecondCast() {
        var other = TABLE.offset(6, 0, 0);
        var equipped = WorldStation.ticCastingTable(other, CONTROLLER, other.up())
                .withSetup(new ProductionLine.Setup(List.of(MOLD), List.of(), -1));
        stations.add(equipped);
        var brass = ItemKey.smelteryFluid("brass.molten", "熔融黄铜");
        var brick = ItemKey.of("test:seared_brick");
        add(RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table", MOLD, 1,
                consumed(brass, 144), consumed(brick, 1));
        var pin = Map.of(IRON.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(cast));
        for (var stock : List.of(Map.of(METAL, 432), Map.of(METAL, 432, brass, 144, brick, 1))) {
            var plan = ProductionPlanner.plan(IRON, 3, true, stock, stations, source, pin);
            assertTrue(plan.success, plan.summary);
            assertEquals(1, plan.stages.size(), plan.summary);
            var stage = plan.stages.get(0);
            assertEquals(other, stage.station.pos);
            var selected = com.gtnhrts.production.execution.ProductionJob.StationSelectionPolicy
                    .selectNearestNonMachineStation(stations, stage, TABLE, null, Set.of());
            assertEquals(other, selected.pos, "Execution must retain the mold selected by the planner");
            assertEquals(3, stage.batches);
            assertTrue(stage.requiredTools.isEmpty());
            assertEquals(Map.of(MOLD, 1), stage.recipe.supplied());
            assertSame(cast, stage.recipe.physical());
            assertEquals(2, stage.recipe.physical().inputs.size());
            assertFalse(plan.baseResourcesUsed.containsKey(MOLD));
            assertFalse(plan.baseResourcesUsed.containsKey(brick));
        }
        assertFalse(ProductionPlanner.plan(MOLD, 1, Map.of(), stations, source).success);
        stations.remove(equipped);
        assertFalse(ProductionPlanner.plan(IRON, 1, Map.of(METAL, 144), stations, source).success);
    }

    @Test
    void installedCastCannotSupplyAnotherTableAnotherShapeOrASacrificialPattern() {
        var local = stations.get(1).withSetup(
                new ProductionLine.Setup(List.of(MOLD), List.of(), -1));
        var variant = cast.atStation(local);
        assertEquals(Map.of(MOLD, 1), variant.supplied());
        assertFalse(StageMetrics.machineSlots(variant).fits(stations.get(1), variant));
        var wrong = local.withSetup(new ProductionLine.Setup(
                List.of(ItemKey.of(MOLD.registryId, 2)), List.of(), -1));
        assertSame(cast, cast.atStation(wrong));
        var sacrificial = add(RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table",
                ItemKey.of("test:new_cast"), 1, consumed(METAL, 144), consumed(MOLD, 1));
        assertSame(sacrificial, sacrificial.atStation(local));
    }

    @Test
    void stockedMetalAndMoldDoNotSplitAnOrderBetweenTwoFurnaces() {
        ItemKey frame = ItemKey.of("test:frame");
        ItemKey machine = ItemKey.of("test:machine");
        add(RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", frame, 1, consumed(IRON, 3));
        add(RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", machine, 1, consumed(frame, 1), consumed(IRON, 1));
        Map<ItemKey, Integer> stock = Map.of(DUST, 4, METAL, 432, MOLD, 1);
        List<ProductionPlan> previews = new ArrayList<>();
        ProductionPlan plan = ProductionPlanner.planWithPreview(machine, 1, true, stock, stations, source, Map.of(),
                null, null, previews::add, () -> false);
        assertTrue(plan.success, plan.summary);
        assertTrue(plan.stages.stream().noneMatch(s -> s.recipe.isTinkersSmelteryRecipe()));
        assertEquals(4, plan.stages.stream().filter(s -> s.recipe == furnace).mapToInt(s -> s.batches).sum());
        RecipeTreeNode tree = previews.get(0).rootTree;
        assertSame(furnace, tree.children.get(0).children.get(0).recipe);
        assertSame(furnace, tree.children.get(1).recipe);
    }

    @Test
    void betterYieldDoesNotOverrideAnExecutableFurnaceRoute() {
        add(RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", METAL, 288, consumed(ORE, 1));
        Map<ItemKey, Integer> stock = Map.of(ORE, 16, DUST, 32, MOLD, 1);
        ProductionPlan plan = ProductionPlanner.plan(IRON, 32, stock, stations, source);
        assertTrue(plan.success, plan.summary);
        assertSame(furnace, plan.rootTree.recipe);
        assertEquals(32, plan.baseResourcesUsed.get(DUST));
        assertFalse(plan.baseResourcesUsed.containsKey(ORE));
    }

    @Test
    void anvilUsesOrdinaryFurnacesForBothBatchesUnlessOreRunsOut() {
        // 五个铁块需 45 锭，库存抵扣 9 锭后要补 36 锭。另一道工序还要 3 锭。
        ItemKey block = ItemKey.of("minecraft:iron_block");
        ItemKey anvil = ItemKey.of("minecraft:anvil");
        stations.add(WorldStation.gtMachine(new BlockPos3(5, 64, 0), "gt.recipe.compressor", "蒸汽压缩机", 0, 1, -1));
        stations.add(WorldStation.vanillaFurnace(new BlockPos3(6, 64, 0)));
        stations.add(WorldStation.vanillaFurnace(new BlockPos3(7, 64, 0)));
        RecipeStep smelt = add(RecipeStep.Kind.SMELTING, "vanilla:furnace", IRON, 1, consumed(ORE, 1));
        add(RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", METAL, 144, consumed(ORE, 1));
        add(RecipeStep.Kind.GT_MACHINE, "gt.recipe.compressor", block, 1, consumed(IRON, 9));
        add(RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", anvil, 1, consumed(block, 5), consumed(IRON, 3));
        Map<ItemKey, Integer> full = Map.of(IRON, 9, ORE, 39, MOLD, 1, METAL, 31 * 144);
        ProductionPlan plan = ProductionPlanner.plan(anvil, 1, full, stations, source);
        assertTrue(plan.success, plan.summary);
        assertTrue(plan.stages.stream().noneMatch(s -> s.recipe.isTinkersSmelteryRecipe()));
        assertEquals(39, plan.stages.stream().filter(s -> s.recipe == smelt).mapToInt(s -> s.batches).sum());

        Map<ItemKey, Integer> limited = Map.of(IRON, 9, ORE, 8, MOLD, 1, METAL, 31 * 144);
        ProductionPlan mixed = ProductionPlanner.plan(anvil, 1, limited, stations, source);
        assertTrue(mixed.success, mixed.summary);
        assertEquals(36, mixed.stages.stream().filter(s -> s.recipe == cast).mapToInt(s -> s.batches).sum());
        assertEquals(3, mixed.stages.stream().filter(s -> s.recipe == smelt).mapToInt(s -> s.batches).sum());
        assertEquals(8, mixed.baseResourcesUsed.get(ORE));
    }

    @Test
    void missingMaterialsShowFurnaceInputsButACompleteCastingRouteBeatsAMissingOne() {
        ProductionPlan missing = ProductionPlanner.plan(IRON, 8, Map.of(MOLD, 1, METAL, 7 * 144), stations, source);
        assertFalse(missing.success);
        assertSame(furnace, missing.rootTree.recipe);
        assertEquals(DUST, missing.missing.get(0).item);
        assertEquals(8, missing.missing.get(0).missingCount);
        ProductionPlan ready = ProductionPlanner.plan(IRON, 8, Map.of(MOLD, 1, METAL, 8 * 144), stations, source);
        assertTrue(ready.success, ready.summary);
        assertSame(cast, ready.rootTree.recipe);
    }

    @Test
    void aRefillHintMustNotForceCastingAfterOrdinaryStockArrives() {
        ProductionPlan previous = ProductionPlanner.plan(IRON, 1, Map.of(MOLD, 1, METAL, 144), stations, source);
        assertSame(cast, previous.rootTree.recipe);
        Map<String, String> choices = new LinkedHashMap<>();
        PlanDiagnostics.collectDiagnosticGuidedPins(previous.rootTree, choices);
        refills.remember(IRON, 1, Map.of(), choices, Map.of(MOLD, 1), stations, PlanDiagnostics.replaySource(previous.rootTree));
        Map<ItemKey, Integer> stock = Map.of(MOLD, 1, METAL, 144, DUST, 1);
        assertNotNull(refills.lookup(IRON, 1, Map.of(), stock, stations));
        ProductionPlan plan = ProductionPlanner.plan(IRON, 1, stock, stations, source);
        assertTrue(plan.success, plan.summary);
        assertSame(furnace, plan.rootTree.recipe);
    }

    @Test
    void ordinaryAssemblyCannotHideAnOptionalCastingBasinUpstream() {
        ItemKey blank = ItemKey.of("test:cast_blank");
        ItemKey plate = ItemKey.of("test:plate");
        ItemKey frame = ItemKey.of("test:frame");
        BlockPos3 basin = new BlockPos3(0, 64, 1);
        stations.add(WorldStation.ticCastingBasin(basin, CONTROLLER, basin.up()));
        add(RecipeStep.Kind.TIC_CASTING_BASIN, "tconstruct:casting_basin", blank, 1, consumed(METAL, 144));
        add(RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", plate, 1, consumed(blank, 1));
        add(RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", plate, 1, consumed(IRON, 2));
        add(RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", frame, 1, consumed(plate, 1));
        Map<ItemKey, Integer> stock = Map.of(METAL, 144, DUST, 2);
        for (ItemKey target : List.of(plate, frame)) {
            List<ProductionPlan> previews = new ArrayList<>();
            ProductionPlan plan = ProductionPlanner.planWithPreview(target, 1, true, stock, stations, source,
                    Map.of(), null, null, previews::add, () -> false);
            assertTrue(plan.success, plan.summary);
            assertTrue(plan.stages.stream().noneMatch(s -> s.recipe.isTinkersSmelteryRecipe()), target.displayName);
            assertEquals(2, plan.baseResourcesUsed.get(DUST));
            RecipeTreeNode tree = previews.get(0).rootTree;
            RecipeTreeNode previewPlate = target == plate ? tree : tree.children.get(0);
            assertEquals(IRON, previewPlate.children.get(0).item);
        }
    }

    @Test
    void castingRemainsSelectableAndAnExplicitPinWins() {
        Map<ItemKey, Integer> stock = Map.of(DUST, 2, METAL, 288, MOLD, 1);
        Map<String, String> pin = Map.of(IRON.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(cast));
        ProductionPlan plan = ProductionPlanner.plan(IRON, 2, true, stock, stations, source, pin);
        assertTrue(plan.success, plan.summary);
        assertSame(cast, plan.rootTree.recipe);
        assertEquals(List.of(furnace, cast), ProductionPlanner.recipeChoiceCandidates(IRON, 2, stock, stations, source, null));
        assertEquals(List.of(furnace, cast), ProductionPlanner.diagnosticRecipeChoices(IRON, source));
    }

    @Test
    void equivalentIngredientUsesTheOrdinaryMachineBeforeCasting() {
        ItemKey sheet = ItemKey.of("test:rolled_sheet");
        ItemKey blank = ItemKey.of("test:cast_sheet");
        ItemKey cover = ItemKey.of("test:cover");
        add(RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table", blank, 1, consumed(METAL, 144));
        add(RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", sheet, 1, consumed(IRON, 1));
        add(RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", cover, 1,
                IngredientSpec.consumedAny(List.of(blank, sheet), 1, "板"));
        Map<ItemKey, Integer> stock = Map.of(METAL, 144, DUST, 1);
        ProductionPlan plan = ProductionPlanner.plan(cover, 1, stock, stations, source);
        assertTrue(plan.success, plan.summary);
        assertTrue(plan.stages.stream().noneMatch(s -> s.recipe.isTinkersSmelteryRecipe()));
        ProductionPlan onlyCast = ProductionPlanner.plan(cover, 1, Map.of(METAL, 144), stations, source);
        assertTrue(onlyCast.success, onlyCast.summary);
        assertEquals(blank, onlyCast.stages.get(0).recipe.primaryOutput);
    }

    @Test
    void sameNameTankAndSmelteryPinsStayIndependent() {
        ItemKey tank = ItemKey.fluid(METAL.getSmelteryFluidName());
        String gt = "gt.recipe.fluidextractor||gt:1:iron";
        String tic = "tconstruct:smeltery||tic_melt:iron";
        Map<String, String> gtOnly = Map.of(tank.canonicalKey(), gt);
        Map<String, String> ticOnly = Map.of(METAL.canonicalKey(), tic);
        assertNull(ProductionQueue.lookupPinnedValue(gtOnly, METAL));
        assertFalse(ProductionQueue.hasDirectPinForAlternative(gtOnly, METAL));
        assertNull(ProductionQueue.lookupPinnedValue(ticOnly, tank));
        assertFalse(ProductionQueue.hasDirectPinForAlternative(ticOnly, tank));
        assertEquals(tic, ProductionQueue.lookupPinnedValue(Map.of(tank.canonicalKey(), tic), METAL));
        assertEquals(gt, ProductionQueue.lookupPinnedValue(gtOnly, tank));
    }

    @Test
    void pinnedNuggetTopsUpOnlyMissingMetalInTheLinkedTank() {
        ItemKey nugget = new ItemKey("minecraft:iron_nugget", 0, "铁粒", Set.of("nuggetIron"));
        stations.set(0, WorldStation.ticSmeltery(CONTROLLER, Map.of(METAL, 128)));
        add(RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", METAL, 288, consumed(ORE, 1));
        RecipeStep melt = add(RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", METAL, 16, consumed(nugget, 1));
        List<PinnedRecipeSpec.SlotInput> card = List.of(PinnedRecipeSpec.SlotInput.single(nugget, 1));
        Map<String, String> pins = Map.of(IRON.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(cast),
                METAL.canonicalKey(), PinnedRecipeSpec.encodeWithFocusedInputs(melt, card));
        ProductionPlan plan = ProductionPlanner.plan(IRON, 1, true,
                Map.of(METAL, 128, MOLD, 1, nugget, 1, ORE, 1), stations, source, pins);
        assertTrue(plan.success, plan.summary);
        assertEquals(2, plan.stages.size());
        assertEquals(1, plan.stages.get(0).batches);
        assertEquals(Map.of(nugget, 1), plan.stages.get(0).consumedInputs);
        assertEquals(144, plan.stages.get(1).consumedInputs.get(METAL).intValue());
        assertFalse(plan.baseResourcesUsed.containsKey(ORE));
    }

    @Test
    void insufficientDustOrAbsentFurnaceStillAllowsMeltingAndCasting() {
        RecipeStep melt = add(RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", METAL, 288, consumed(ORE, 1));
        ProductionPlan plan = ProductionPlanner.plan(IRON, 4, Map.of(DUST, 3, MOLD, 1, ORE, 2), stations, source);
        assertTrue(plan.success, plan.summary);
        assertSame(cast, plan.rootTree.recipe);
        assertSame(melt, plan.stages.get(0).recipe);
        assertEquals(2, plan.stages.get(0).batches);
        assertEquals(CONTROLLER, plan.stages.get(0).station.pos);
        assertFalse(plan.baseResourcesUsed.containsKey(DUST));
        stations.remove(FURNACE);
        ProductionPlan only = ProductionPlanner.plan(IRON, 4, Map.of(DUST, 4, MOLD, 1, METAL, 576), stations, source);
        assertTrue(only.success, only.summary);
        assertSame(cast, only.rootTree.recipe);
    }
}
