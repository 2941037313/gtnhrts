package com.gtnhrts.production.recipe;

import com.gtnhrts.ui.planner.RtsTreeLayout;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证生产队列增删改状态流转、NEI 置顶配方覆盖机制、层级化配方树节点生成
 * （涵盖成功规划树与缺料诊断树），以及无重叠的树形几何排版布局 {@code RtsTreeLayout}。
 */
class ProductionQueueAndTreeTest {
    private static final ItemKey BRONZE_INGOT = ItemKey.of("gregtech:ingot_bronze", 0, "Bronze Ingot");
    private static final ItemKey BRONZE_PLATE = ItemKey.of("gregtech:plate_bronze", 0, "Bronze Plate");
    private static final ItemKey GT_HAMMER = ItemKey.of("gregtech:tool_hammer", ItemKey.WILDCARD_META, "Bronze Hammer");

    private static IRecipeSource plateRecipes() {
        Map<String, List<RecipeStep>> map = new LinkedHashMap<>();
        List<RecipeStep> list = new ArrayList<>();
        list.add(new RecipeStep(
                "gt:hammer:bronze_plate",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.hammer",
                1, -1, 60,
                Collections.singletonList(IngredientSpec.consumed(BRONZE_INGOT, 3)),
                Collections.emptyList(), false,
                BRONZE_PLATE, 2, Collections.emptyList()
        ));
        list.add(new RecipeStep(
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
        map.put(BRONZE_PLATE.canonicalKey(), list);
        return target -> map.getOrDefault(target.canonicalKey(), Collections.emptyList());
    }

    @Test
    void treePreviewPublishesShortagesWhileKeepingExecutionAndCancellationSeparate() {
        List<ProductionPlan> early = new ArrayList<>();
        ItemKey component = ItemKey.of("test:component");
        ItemKey machine = ItemKey.of("test:centrifuge");
        RecipeStep craft = new RecipeStep("hand", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(IngredientSpec.consumed(component, 3)), List.of(), false, machine, 1, List.of());
        IRecipeSource source = item -> item.equals(machine) ? List.of(craft) : List.of();
        ProductionPlan full = ProductionPlanner.planWithPreview(machine, 1, true, Map.of(component, 1), List.of(),
                source, Map.of(), null, null, early::add, () -> false);
        assertEquals(1, early.size());
        assertEquals(2, early.get(0).missing.get(0).missingCount);
        assertEquals(early.get(0).routeMaterialShortfalls, full.routeMaterialShortfalls);
        assertTrue(early.get(0).stages.isEmpty());
        assertThrows(java.util.concurrent.CancellationException.class, () -> ProductionPlanner.planWithPreview(
                machine, 1, true, Map.of(component, 3), List.of(), source, Map.of(), null, null,
                null, () -> true));
    }

    @Test
    void concreteGridCanFillEveryCellWithAWholeStackInOneTrip() {
        ItemKey brick = ItemKey.of("test:brick");
        ItemKey block = ItemKey.of("test:brick_block");
        var cell = IngredientSpec.consumed(brick, 1);
        RecipeStep recipe = new RecipeStep("grid:bricks", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(IngredientSpec.consumed(brick, 4)), List.of(cell, cell, cell, cell), true, block, 1, List.of());
        for (int amount : new int[]{36, 64, 97}) {
            ProductionPlan plan = ProductionPlanner.plan(block, amount, Map.of(brick, 4 * amount), List.of(),
                    key -> key.equals(block) ? List.of(recipe) : List.of());
            assertTrue(plan.success, plan.summary);
            assertEquals((amount + 63) / 64, plan.stages.size());
            assertEquals(4 * amount, plan.stages.stream().mapToInt(s -> s.consumedInputs.get(brick)).sum());
            assertTrue(plan.stages.stream().allMatch(s -> s.batches <= 64));
        }
    }

    @Test
    void bulkHandCraftKeepsEachWaveWithinAStackAndProducesTheWholeOrder() {
        ItemKey brick = ItemKey.of("test:brick");
        ItemKey block = ItemKey.of("test:brick_block");
        RecipeStep recipe = new RecipeStep("grid:bricks", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(IngredientSpec.consumed(brick, 4)), List.of(), false, block, 1, List.of());
        ProductionPlan plan = ProductionPlanner.plan(block, 36, Map.of(brick, 144), List.of(),
                key -> key.equals(block) ? List.of(recipe) : List.of());
        assertTrue(plan.success, plan.summary);
        assertTrue(plan.stages.size() >= 3);
        assertEquals(36, plan.stages.stream().mapToInt(stage -> stage.expectedOutputCount).sum());
        assertEquals(144, plan.rootTree.children.get(0).requiredCount);
        assertTrue(plan.stages.stream().allMatch(stage -> stage.consumedInputs.get(brick) <= 64));
    }

    @Test
    void circuitTreeShowsAllWavesIncludingNestedProcessorsAndExistingStock() {
        String machine = "gt.recipe.circuitassembler";
        ItemKey assembly = ItemKey.of("test:assembly");
        ItemKey processor = ItemKey.of("test:processor");
        ItemKey chip = ItemKey.of("test:chip");
        ItemKey solder = ItemKey.fluid("molten.solderingalloy");
        RecipeStep build = new RecipeStep("assembly", RecipeStep.Kind.GT_MACHINE, machine, 2, -1, 400,
                List.of(IngredientSpec.consumed(ItemKey.of("test:board"), 1), IngredientSpec.consumed(processor, 2),
                        IngredientSpec.consumed(ItemKey.of("test:coil"), 4), IngredientSpec.consumed(ItemKey.of("test:cap"), 8),
                        IngredientSpec.consumed(ItemKey.of("test:ram"), 4), IngredientSpec.consumed(ItemKey.of("test:wire"), 8),
                        IngredientSpec.consumed(solder, 144)), List.of(), false, assembly, 1, List.of());
        RecipeStep processors = new RecipeStep("processor", RecipeStep.Kind.GT_MACHINE, machine, 2, -1, 20,
                List.of(IngredientSpec.consumed(chip, 1)), List.of(), false, processor, 1, List.of());
        Map<ItemKey, List<RecipeStep>> recipes = Map.of(assembly, List.of(build), processor, List.of(processors));
        List<WorldStation> stations = List.of(WorldStation.gtMachine(new BlockPos3(1, 64, 0), machine, "MV", 2, 1, -1));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        for (IngredientSpec spec : build.inputs) stock.put(spec.alternatives.get(0), spec.count * 256);
        stock.put(chip, 512);
        for (int existing : List.of(0, 80)) {
            stock.put(processor, existing);
            ProductionPlan plan = ProductionPlanner.plan(assembly, 256, true, stock, stations,
                    item -> recipes.getOrDefault(item, List.of()), Map.of(processor.canonicalKey(), PinnedRecipeSpec.encode(processors)));
            assertTrue(plan.success, plan.summary);
            int consumed = plan.stages.stream().mapToInt(stage -> stage.consumedInputs.getOrDefault(processor, 0)).sum();
            assertEquals(512, consumed);
            RecipeTreeNode cpu = plan.rootTree.children.stream().filter(n -> processor.equals(n.item)).findFirst().orElseThrow();
            assertEquals(consumed, cpu.requiredCount);
            assertEquals(existing, cpu.fromStockCount);
            assertEquals(512 - existing, cpu.craftedCount);
            assertEquals(512 - existing, cpu.batches);
            assertTrue(cpu.statusNote.contains(" x" + cpu.batches), cpu.statusNote);
            assertEquals(512 - existing, cpu.children.get(0).requiredCount);
            assertEquals(144 * 256, plan.rootTree.children.stream().filter(n -> n.item.equals(solder))
                    .findFirst().orElseThrow().requiredCount);
        }
    }

    @Test
    void mixedInputsKeepTheirActualAmountsAndProductionStagesAfterBacktracking() {
        ItemKey oak = ItemKey.of("test:oak");
        ItemKey birch = ItemKey.of("test:birch");
        ItemKey a = ItemKey.of("test:oak_plank");
        ItemKey b = ItemKey.of("test:birch_plank");
        ItemKey box = ItemKey.of("test:box");
        RecipeStep cutA = new RecipeStep("oak", RecipeStep.Kind.CRAFTING_2X2, "bench", 0, -1, 1,
                List.of(IngredientSpec.consumed(oak, 1)), List.of(), false, a, 2, List.of());
        RecipeStep cutB = new RecipeStep("birch", RecipeStep.Kind.CRAFTING_2X2, "bench", 0, -1, 1,
                List.of(IngredientSpec.consumed(birch, 1)), List.of(), false, b, 2, List.of());
        RecipeStep build = new RecipeStep("box", RecipeStep.Kind.CRAFTING_2X2, "bench", 0, -1, 1,
                List.of(IngredientSpec.consumedAny(List.of(a, b), 3, "planks")), List.of(), false, box, 1, List.of());
        Map<ItemKey, List<RecipeStep>> recipes = Map.of(a, List.of(cutA), b, List.of(cutB), box, List.of(build));
        for (var stock : List.of(Map.of(oak, 1, birch, 1), Map.of(a, 1, b, 2), Map.of(a, 1, birch, 1))) {
            ProductionPlan plan = ProductionPlanner.plan(box, 1, true, stock, List.of(),
                    item -> recipes.getOrDefault(item, List.of()), Map.of());
            assertTrue(plan.success, plan.summary);
            var use = plan.stages.get(plan.stages.size() - 1);
            int expectedSteps = (stock.containsKey(oak) ? 1 : 0) + (stock.containsKey(birch) ? 1 : 0);
            assertEquals(expectedSteps + 1, plan.stages.size(), stock.toString());
            assertEquals(expectedSteps, use.dependsOn.size());
            assertEquals(2, plan.rootTree.children.size());
            for (var input : plan.rootTree.children) {
                assertEquals(use.consumedInputs.get(input.item), input.requiredCount);
                assertEquals(stock.getOrDefault(input.item, 0), input.fromStockCount);
            }
        }
    }

    @Test
    void overproductionFromEarlierWavesIsNotReservedAsStartingInventory() {
        ItemKey clay = ItemKey.of("test:clay");
        ItemKey brick = ItemKey.of("test:brick");
        ItemKey block = ItemKey.of("test:brick_block");
        RecipeStep bricks = new RecipeStep("bricks", RecipeStep.Kind.CRAFTING_2X2, "bench", 0, -1, 1,
                List.of(IngredientSpec.consumed(clay, 1)), List.of(), false, brick, 3, List.of());
        RecipeStep blocks = new RecipeStep("blocks", RecipeStep.Kind.CRAFTING_2X2, "bench", 0, -1, 1,
                List.of(IngredientSpec.consumed(brick, 4)), List.of(), false, block, 1, List.of());
        Map<ItemKey, List<RecipeStep>> recipes = Map.of(brick, List.of(bricks), block, List.of(blocks));
        ProductionPlan plan = ProductionPlanner.plan(block, 36, Map.of(clay, 48), List.of(),
                item -> recipes.getOrDefault(item, List.of()));
        assertTrue(plan.success, plan.summary);
        RecipeTreeNode supply = plan.rootTree.children.get(0);
        assertEquals(144, supply.requiredCount);
        assertEquals(144, supply.craftedCount);
        assertEquals(0, supply.fromStockCount);
        assertEquals(3, supply.fromEarlierStages);
        assertEquals(Map.of(clay, 48), plan.baseResourcesUsed);
    }

    @Test
    void failedPlanShowsKnownShortageEvenWhenRootWasMarkedReachable() {
        ProductionPlan plan = ProductionPlan.fail(BRONZE_PLATE, 1, Map.of(),
                List.of(new ProductionPlan.MissingRequirement(BRONZE_INGOT, 2, "Missing 2")),
                RecipeTreeNode.fromStock(BRONZE_PLATE, 1, false), "failed");
        assertEquals("Bronze Ingot ×2", plan.routeMaterialShortfalls);
        RecipeTreeNode unresolved = RecipeTreeNode.unverifiedLeaf(BRONZE_PLATE, 3, 1, false);
        assertTrue(unresolved.hasUnverifiedBranch);
        assertEquals(1, unresolved.fromStockCount);
        assertTrue(ProductionPlanner.collectLeafMissingRequirements(unresolved).isEmpty());
    }

    @Test
    void changingAnEarlierOrderInvalidatesOnlyAffectedReservations() {
        ProductionQueue queue = new ProductionQueue();
        for (int i = 0; i < 3; i++) queue.addNewEntryWithPinnedRecipe(BRONZE_PLATE, null, 2, null);
        List<WorldStation> stations = List.of(WorldStation.gtMachine(
                new BlockPos3(2, 64, 0), "gt.recipe.hammer", "Steam Forge Hammer", 1, 102, -1));
        Map<ItemKey, Integer> stock = Map.of(BRONZE_INGOT, 9);
        queue.replanAll(stock, stations, plateRecipes());
        ProductionQueue.QueueEntry selected = queue.getSelectedEntry();
        ProductionPlan first = queue.getEntries().get(0).getLastPlan();
        assertTrue(selected.getLastPlan().success);
        queue.adjustCount(1, 0);
        assertNotNull(selected.getLastPlan());
        queue.adjustCount(1, 2);
        assertSame(first, queue.getEntries().get(0).getLastPlan());
        assertNull(queue.getEntries().get(1).getLastPlan());
        assertNull(selected.getLastPlan());
        queue.replanAll(stock, stations, plateRecipes());
        assertFalse(selected.getLastPlan().success);
        queue.remove(1);
        assertSame(selected, queue.getSelectedEntry());
        assertNull(selected.getLastPlan());
        queue.replanAll(stock, stations, plateRecipes());
        assertTrue(selected.getLastPlan().success);
    }

    @Test
    void mergedOrdersAndRecipeChangesDropOnlyObsoletePreviews() {
        ProductionQueue queue = new ProductionQueue();
        queue.addOrIncrement(BRONZE_PLATE, null, 2);
        ProductionQueue.QueueEntry entry = queue.getSelectedEntry();
        ProductionPlan plan = ProductionPlanner.plan(BRONZE_PLATE, 2, Map.of(), List.of(), plateRecipes());
        entry.setLastPlan(plan);
        queue.setOrAdd(BRONZE_PLATE, null, 2);
        assertSame(plan, entry.getLastPlan());
        queue.addOrIncrement(BRONZE_PLATE, null, 1);
        assertNull(entry.getLastPlan());
        entry.setLastPlan(plan);
        queue.setEntryPinnedRecipe(0, "gt.recipe.hammer");
        assertNull(entry.getLastPlan());
        entry.setLastPlan(plan);
        entry.setRoutePin(BRONZE_PLATE, "vanilla:crafting_table");
        assertNull(entry.getLastPlan());
    }

    @Test
    void neiHeartTracksChangesAndKeepsExplicitOrderChoice() {
        ProductionQueue queue = new ProductionQueue();
        String key = BRONZE_PLATE.canonicalKey();
        queue.addOrIncrement(BRONZE_PLATE, null, 3);
        ProductionQueue.QueueEntry entry = queue.getSelectedEntry();
        queue.replaceNeiFavorites(Collections.singletonMap(key, "gt.recipe.hammer"));
        assertEquals("gt.recipe.hammer", queue.getEffectivePinnedRecipes(entry).get(key));
        queue.replaceNeiFavorites(Collections.singletonMap(key, "vanilla:crafting_table"));
        assertEquals("vanilla:crafting_table", queue.getEffectivePinnedRecipes(entry).get(key));
        entry.setRoutePin(BRONZE_PLATE, "gt.recipe.bender");
        assertEquals("gt.recipe.bender", queue.getEffectivePinnedRecipes(entry).get(key));
        queue.replaceNeiFavorites(Collections.emptyMap());
        assertFalse(queue.getEffectivePinnedRecipes(BRONZE_PLATE, 3).containsKey(key));
        assertEquals("gt.recipe.bender", queue.getEffectivePinnedRecipes(entry).get(key));
    }

    @Test
    void exactManualPinsSelectDifferentRoutesAfterRestartInEachWorld(@TempDir Path dir) {
        IRecipeSource source = plateRecipes();
        List<RecipeStep> choices = source.findRecipesProducing(BRONZE_PLATE);
        List<WorldStation> stations = List.of(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Table"),
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), choices.get(0).machineId, "Hammer", 1, 102, -1));
        Map<ItemKey, Integer> stock = Map.of(BRONZE_INGOT, 4, GT_HAMMER, 1);

        ProductionQueue original = new ProductionQueue();
        for (RecipeStep choice : choices) {
            original.useSuccessfulRecipeWorld(dir.resolve(choice.kind.name() + ".json").toFile());
            assertTrue(original.manualPins().isEmpty());
            original.pinRecipe(BRONZE_PLATE, PinnedRecipeSpec.encodeIndexedChoice(choice));
        }
        original.useSuccessfulRecipeWorld(null);

        // 用新队列重新规划，确保实际执行的步骤也遵循各存档的钉选。
        for (RecipeStep choice : choices) {
            ProductionQueue reopened = new ProductionQueue();
            reopened.useSuccessfulRecipeWorld(dir.resolve(choice.kind.name() + ".json").toFile());
            reopened.addOrIncrement(BRONZE_PLATE, null, 2);
            reopened.replanAll(stock, stations, source);
            ProductionPlan plan = reopened.getSelectedEntry().getLastPlan();
            assertTrue(plan.success, plan.summary);
            assertEquals(choice.recipeId, plan.stages.get(0).recipe.recipeId);
        }
    }

    @Test
    void deletingManualRouteKeepsOtherNeiRouteAcrossReload(@TempDir Path dir) {
        java.io.File world = dir.resolve("world.json").toFile();
        String key = BRONZE_PLATE.canonicalKey();
        ProductionQueue queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(world);
        queue.replaceNeiFavorites(Map.of(key, "workbench"));
        queue.pinRecipe(BRONZE_PLATE, "bender");
        assertEquals("bender", queue.getPinnedRecipes().get(key));

        ProductionQueue reopened = new ProductionQueue();
        reopened.useSuccessfulRecipeWorld(world);
        reopened.replaceNeiFavorites(Map.of(key, "workbench"));
        assertEquals("bender", reopened.manualPins().get(key));
        assertTrue(reopened.unpinRecipe(key));
        assertEquals("workbench", reopened.getPinnedRecipes().get(key));
        reopened.useSuccessfulRecipeWorld(null);
        reopened.useSuccessfulRecipeWorld(world);
        assertTrue(reopened.manualPins().isEmpty());
        assertEquals("workbench", reopened.getPinnedRecipes().get(key));
    }

    @Test
    void queueAddMergeAdjustAndPinnedRecipeOverride() {
        ProductionQueue queue = new ProductionQueue();
        int i1 = queue.addOrIncrement(BRONZE_PLATE, null, 2);
        int i2 = queue.addOrIncrement(BRONZE_PLATE, null, 2);
        assertEquals(0, i1);
        assertEquals(0, i2, "Adding same item should merge into existing queue row");
        assertEquals(4, queue.getSelectedEntry().getCount());

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(BRONZE_INGOT, 12);
        stock.put(GT_HAMMER, 1);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.hammer", "Steam Forge Hammer", 1, 102, -1),
                WorldStation.craftingStation(new BlockPos3(4, 64, 0), "Crafting Station")
        );

        // 默认策略：优先选用产率更高的蒸汽锻造锤
        queue.replanAll(stock, stations, plateRecipes());
        ProductionPlan defaultPlan = queue.getSelectedEntry().getLastPlan();
        assertTrue(defaultPlan.success);
        assertEquals("gt.recipe.hammer", defaultPlan.stages.get(0).station.machineId);
        assertNotNull(defaultPlan.rootTree);
        assertEquals(1, defaultPlan.rootTree.children.size());

        // 玩家在 NEI 配方界面手动置顶了工作台配方 -> 规划器严格尊重玩家置顶偏好！
        queue.pinRecipe(BRONZE_PLATE, "vanilla:crafting_table");
        queue.replanAll(stock, stations, plateRecipes());
        ProductionPlan pinnedPlan = queue.getSelectedEntry().getLastPlan();
        assertTrue(pinnedPlan.success);
        assertEquals(StationType.CRAFTING_STATION, pinnedPlan.stages.get(0).station.type);
        assertEquals(4, pinnedPlan.stages.get(0).batches);
        assertEquals(2, pinnedPlan.rootTree.children.size(), "Crafting recipe tree has ingot + hammer children");

        // 验证 RtsTreeLayout 对父节点与 2 个子节点的横向排版互不重叠
        RtsTreeLayout.TreeVolume vol = RtsTreeLayout.layout(pinnedPlan.rootTree);
        assertEquals(3, vol.nodes.size());
        RtsTreeLayout.PositionedNode leftChild = vol.nodes.get(1);
        RtsTreeLayout.PositionedNode rightChild = vol.nodes.get(2);
        assertTrue(leftChild.x + leftChild.width <= rightChild.x,
                "Sibling tree nodes must never overlap horizontally");
    }

    @Test
    void changingGlobalPinsLeavesExplicitOrderChoicesAlone() {
        ProductionQueue queue = new ProductionQueue();
        String key = BRONZE_PLATE.canonicalKey();
        queue.addWithPinnedRecipe(BRONZE_PLATE, null, 2, "bender");
        var order = queue.getSelectedEntry();
        queue.addOrIncrement(BRONZE_PLATE, null, 1);
        var normal = queue.getSelectedEntry();
        assertFalse(queue.unpinRecipe(key));
        queue.pinRecipe(BRONZE_PLATE, "hammer");
        assertEquals("bender", queue.getEffectivePinnedRecipes(order).get(key));
        assertEquals("hammer", queue.getEffectivePinnedRecipes(normal).get(key));
        assertTrue(queue.unpinRecipe(key));
        assertEquals("bender", queue.getEffectivePinnedRecipes(order).get(key));
        assertNull(queue.getEffectivePinnedRecipes(normal).get(key));
        queue.pinRecipe(BRONZE_PLATE, "bender");
        queue.clearPinnedRecipes();
        assertEquals("bender", queue.getEffectivePinnedRecipes(order).get(key));
        assertNull(queue.getEffectivePinnedRecipes(normal).get(key));
    }

    @Test
    void treeOrdersByInstalledEquipmentEvenWhenMaterialsAreMissingAndKeepsPins() {
        IRecipeSource source = plateRecipes();
        var original = ProductionPlanner.diagnosticRecipeChoices(BRONZE_PLATE, source);
        var hammer = original.get(0);
        var craft = original.get(1);
        var pin = PinnedRecipeSpec.encodeMenuChoice(hammer, null);
        var table = WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Table");
        var choices = ProductionPlanner.treeRecipeChoices(BRONZE_PLATE, source, List.of(table));
        assertEquals(List.of(craft), choices.matching());
        assertSame(table, choices.station(craft));
        assertNull(choices.station(hammer));
        assertEquals(List.of(craft, hammer), choices.recipes());
        assertTrue(PinnedRecipeSpec.matchesExactRecipe(choices.recipes().get(1), pin));
        assertFalse(ProductionPlanner.plan(BRONZE_PLATE, 1, Map.of(), List.of(table), source).success);
        assertEquals(original, ProductionPlanner.diagnosticRecipeChoices(BRONZE_PLATE, source));
        var machine = WorldStation.gtMachine(new BlockPos3(1, 64, 0), hammer.machineId, "Hammer", 1, 102, -1);
        var peer = WorldStation.gtMachine(new BlockPos3(2, 64, 0), hammer.machineId, "Other", 1, 102, -1);
        var installed = ProductionPlanner.treeRecipeChoices(BRONZE_PLATE, source, List.of(table, machine, peer));
        assertEquals(original, installed.matching());
        assertSame(machine, installed.station(hammer));
        assertThrows(UnsupportedOperationException.class, () -> installed.stations().clear());
        assertNull(new ProductionPlanner.StationChoices(original, 2).station(craft));
        var empty = ProductionPlanner.treeRecipeChoices(BRONZE_PLATE, source, List.of());
        assertTrue(empty.matching().isEmpty());
        assertEquals(original, empty.recipes());
    }

    @Test
    void treeChecksTierCircuitAndSlotsWithinOneProcessAndAllowsHandCrafting() {
        var hammer = ProductionPlanner.diagnosticRecipeChoices(BRONZE_PLATE, plateRecipes()).get(0);
        var highTier = new RecipeStep("high", hammer.kind, hammer.machineId, 2, -1, 20,
                List.of(IngredientSpec.consumed(BRONZE_INGOT, 4)), List.of(), false, BRONZE_PLATE, 1, List.of());
        var circuit = new RecipeStep("circuit", hammer.kind, hammer.machineId, 1, 6, 20,
                List.of(IngredientSpec.consumed(BRONZE_INGOT, 5)), List.of(), false, BRONZE_PLATE, 1, List.of());
        var extraSlot = new RecipeStep("slots", hammer.kind, hammer.machineId, 1, -1, 20,
                List.of(IngredientSpec.consumed(BRONZE_INGOT, 6), IngredientSpec.consumed(ItemKey.of("test:flux"), 1)),
                List.of(), false, BRONZE_PLATE, 1, List.of());
        var hand = new RecipeStep("hand", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(IngredientSpec.consumed(BRONZE_INGOT, 2)), List.of(), false, BRONZE_PLATE, 1, List.of());
        var machine = WorldStation.gtMachine(new BlockPos3(1, 64, 0), hammer.machineId, "Steam", 1, 102, -1)
                .withExtraTag("gt:no_circuit").withExtraTag("gt:in_slots=1");
        IRecipeSource source = key -> List.of(highTier, circuit, hammer, extraSlot, hand);
        var choices = ProductionPlanner.treeRecipeChoices(BRONZE_PLATE, source, List.of(machine));
        assertEquals(List.of(hammer, hand), choices.matching());
        assertSame(machine, choices.station(hammer));
        assertNull(choices.station(hand));
        assertNull(choices.station(highTier));
        assertNull(choices.station(circuit));
        assertNull(choices.station(extraSlot));
        assertEquals(List.of(hammer, hand, highTier, circuit, extraSlot), choices.recipes());
        assertEquals(List.of(hand), ProductionPlanner.treeRecipeChoices(BRONZE_PLATE, source, List.of()).matching());
    }

    @Test
    void chiselNeedsItsToolButNoStationEvenWhenAnotherRecipeRequiresAWorkbench() {
        var stone = ItemKey.of("minecraft:stone");
        var chisel = ItemKey.of("chisel:chisel");
        var carved = ItemKey.of("chisel:stonebrick", 1, "Carved Stone");
        var hand = new RecipeStep("chisel:stone", RecipeStep.Kind.CHISEL, "chisel:chisel", 0, -1, 10,
                List.of(IngredientSpec.consumed(stone, 1), IngredientSpec.tool(List.of(chisel), "Chisel")),
                List.of(), false, carved, 1, List.of());
        var table = new RecipeStep("craft:stone", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                List.of(IngredientSpec.consumed(stone, 9)), List.of(), false, carved, 1, List.of());
        IRecipeSource source = item -> item.equals(carved) ? List.of(table, hand) : List.of();
        var choices = ProductionPlanner.treeRecipeChoices(carved, source, List.of());
        assertEquals(List.of(hand), choices.matching());
        assertEquals(List.of(hand, table), choices.recipes());

        var pin = Map.of(carved.canonicalKey(), PinnedRecipeSpec.encodeMenuChoice(hand, null));
        var missing = ProductionPlanner.plan(carved, 1, true, Map.of(stone, 1), List.of(), source, pin);
        assertFalse(missing.success);
        assertFalse(missing.rootTree.isStationMissing());
        assertTrue(missing.missing.stream().anyMatch(m -> chisel.equals(m.item) && !m.stationMissing));
        var ready = ProductionPlanner.plan(carved, 1, true, Map.of(stone, 1, chisel, 1), List.of(), source, pin);
        assertTrue(ready.success, ready.summary);
        assertEquals(List.of(chisel), ready.stages.get(0).requiredTools);
    }

    @Test
    void diagnosticRecipeBelongsToOneOrderAndSurvivesRetry() {
        ProductionQueue queue = new ProductionQueue();
        IRecipeSource source = plateRecipes();
        List<RecipeStep> choices = ProductionPlanner.diagnosticRecipeChoices(BRONZE_PLATE, source);
        assertEquals(2, choices.size());
        RecipeStep machine = choices.get(0);
        String machinePin = PinnedRecipeSpec.encodeIndexedChoice(machine);
        String tablePin = PinnedRecipeSpec.encodeIndexedChoice(choices.get(1));
        queue.pinRecipe(BRONZE_PLATE, tablePin);
        queue.addNewEntryWithPinnedRecipe(BRONZE_PLATE, null, 2, tablePin);
        ProductionQueue.QueueEntry other = queue.getSelectedEntry();
        ProductionQueue.QueueEntry order = new ProductionQueue.QueueEntry(BRONZE_PLATE, null, 4);
        order.setRoutePin(BRONZE_PLATE, machinePin);
        queue.setLastDiagnosticPlan(order, ProductionPlanner.plan(BRONZE_PLATE, 4, Map.of(), List.of(), source));
        queue.replanAll(Map.of(), List.of(), source);
        assertFalse(order.getLastPlan().success);
        assertEquals(machine.recipeId, order.getLastPlan().rootTree.recipe.recipeId);
        assertEquals(choices.get(1).recipeId, other.getLastPlan().rootTree.recipe.recipeId);
        assertEquals(tablePin, queue.getPinnedRecipes().get(BRONZE_PLATE.canonicalKey()));

        assertEquals(1, queue.restoreDiagnosticEntry(order));
        queue.replanAll(Map.of(BRONZE_INGOT, 6), List.of(WorldStation.gtMachine(
                new BlockPos3(2, 64, 0), machine.machineId, "Steam Forge Hammer", 1, 102, -1)), source);
        assertTrue(order.getLastPlan().success, order.getLastPlan().summary);
        assertEquals(machine.recipeId, order.getLastPlan().stages.get(0).recipe.recipeId);
        assertEquals(4, order.getCount());
        order.setRoutePin(BRONZE_PLATE, null);
        assertEquals(tablePin, queue.getEffectivePinnedRecipes(order).get(BRONZE_PLATE.canonicalKey()));
    }

    @Test
    void automaticChoiceComparesWholeBatchesThenTimeOnAvailableMachine() {
        RecipeStep machine = plateRecipes().findRecipesProducing(BRONZE_PLATE).get(0);
        RecipeStep fastMachine = new RecipeStep("gt:fast", machine.kind, machine.machineId, 1, -1, 20,
                machine.inputs, List.of(), false, BRONZE_PLATE, 2, List.of());
        RecipeStep requiresHv = new RecipeStep("gt:hv", machine.kind, machine.machineId, 3, -1, 1,
                machine.inputs, List.of(), false, BRONZE_PLATE, 4, List.of());
        RecipeStep hand = plateRecipes().findRecipesProducing(BRONZE_PLATE).get(1);
        IRecipeSource source = key -> key.equals(BRONZE_PLATE)
                ? List.of(requiresHv, machine, fastMachine, hand) : List.of();
        List<WorldStation> stations = List.of(WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Table"),
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), machine.machineId, "LV", 1, 102, -1));
        Map<ItemKey, Integer> stock = Map.of(BRONZE_INGOT, 20, GT_HAMMER, 1);
        assertEquals(hand.recipeId, ProductionPlanner.plan(BRONZE_PLATE, 1, stock, stations, source).rootTree.recipe.recipeId);
        assertEquals(fastMachine.recipeId, ProductionPlanner.plan(BRONZE_PLATE, 2, stock, stations, source).rootTree.recipe.recipeId);
        assertEquals(fastMachine.recipeId, ProductionPlanner.plan(BRONZE_PLATE, 1, Map.of(BRONZE_INGOT, 20),
                stations, source).rootTree.recipe.recipeId);
    }

    @Test
    void nestedAndRootRecipesUseReadyPlatesBeforeProcessingMoreRawMaterial() {
        ItemKey pipe = ItemKey.of("test:pipe");
        ItemKey part = ItemKey.of("test:part");
        ItemKey cover = ItemKey.of("test:cover");
        RecipeStep makePart = new RecipeStep("make-part", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumed(BRONZE_INGOT, 1)), List.of(), false, part, 1, List.of());
        RecipeStep detour = new RecipeStep("detour", makePart.kind, makePart.machineId, 0, -1, 1,
                List.of(IngredientSpec.consumed(part, 1)), List.of(), false, pipe, 1, List.of());
        RecipeStep ready = new RecipeStep("ready", makePart.kind, makePart.machineId, 0, -1, 8,
                List.of(IngredientSpec.consumed(BRONZE_PLATE, 2)), List.of(), false, pipe, 1, List.of());
        RecipeStep wrap = new RecipeStep("cover", makePart.kind, makePart.machineId, 0, -1, 1,
                List.of(IngredientSpec.consumed(pipe, 1)), List.of(), false, cover, 1, List.of());
        IRecipeSource source = key -> key.equals(part) ? List.of(makePart) : key.equals(cover) ? List.of(wrap)
                : key.equals(pipe) ? List.of(detour, ready) : List.of();
        Map<ItemKey, Integer> stock = Map.of(BRONZE_PLATE, 2, BRONZE_INGOT, 2);
        for (ItemKey target : List.of(pipe, cover)) {
            ProductionPlan plan = ProductionPlanner.plan(target, 1, stock, List.of(), source);
            assertTrue(plan.success, plan.summary);
            assertEquals("ready", plan.stages.get(0).recipe.recipeId);
        }
        ProductionPlan shortStock = ProductionPlanner.plan(pipe, 2, stock, List.of(), source);
        assertTrue(shortStock.success, shortStock.summary);
        assertEquals("detour", shortStock.rootTree.recipe.recipeId);
        ProductionPlan pinned = ProductionPlanner.plan(pipe, 1, true, stock, List.of(), source,
                Map.of(pipe.canonicalKey(), PinnedRecipeSpec.encode(detour)));
        assertTrue(pinned.success, pinned.summary);
        assertEquals("detour", pinned.rootTree.recipe.recipeId);
    }

    @Test
    void costlyIntermediateDoesNotLookLikeOneCheapInput() {
        ItemKey part = ItemKey.of("test:intermediate");
        RecipeStep expensive = new RecipeStep("part", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumed(BRONZE_INGOT, 9)), List.of(), false, part, 1, List.of());
        RecipeStep viaPart = new RecipeStep("via-part", expensive.kind, expensive.machineId, 0, -1, 1,
                List.of(IngredientSpec.consumed(part, 1)), List.of(), false, BRONZE_PLATE, 1, List.of());
        RecipeStep direct = new RecipeStep("direct", expensive.kind, expensive.machineId, 0, -1, 20,
                List.of(IngredientSpec.consumed(BRONZE_INGOT, 2)), List.of(), false, BRONZE_PLATE, 1, List.of());
        IRecipeSource source = key -> key.equals(part) ? List.of(expensive)
                : key.equals(BRONZE_PLATE) ? List.of(viaPart, direct) : List.of();
        ProductionPlan plan = ProductionPlanner.plan(BRONZE_PLATE, 1, Map.of(BRONZE_INGOT, 10), List.of(), source);
        assertTrue(plan.success, plan.summary);
        assertEquals("direct", plan.rootTree.recipe.recipeId);
        assertEquals(2, plan.baseResourcesUsed.get(BRONZE_INGOT));
    }

    @Test
    void patternStopsForMissingMachineOrMaterialsEvenWithAFeasibleAlternative(@TempDir Path dir) {
        var queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(dir.resolve("world.json").toFile());
        var source = plateRecipes();
        var recipes = source.findRecipesProducing(BRONZE_PLATE);
        var machine = recipes.get(0);
        var table = WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Table");
        var hammer = WorldStation.gtMachine(new BlockPos3(1, 64, 0), machine.machineId, "Hammer", 1, 102, -1);
        queue.addOrIncrement(BRONZE_PLATE, null, 2);
        var row = queue.getSelectedEntry();
        var stock = Map.of(BRONZE_INGOT, 4, GT_HAMMER, 1);
        queue.replanAll(stock, List.of(table), source);
        assertTrue(row.getLastPlan().success);
        String pin = PinnedRecipeSpec.encodeIndexedChoice(machine);
        assertTrue(queue.savePattern(BRONZE_PLATE, pin));
        assertNull(row.getLastPlan());
        queue.replanAll(stock, List.of(table), source);
        assertFalse(row.getLastPlan().success);
        assertFalse(row.getLastPlan().routeStationShortfalls.isEmpty());
        queue.replanAll(Map.of(BRONZE_INGOT, 2), List.of(hammer), source);
        assertFalse(row.getLastPlan().success);
        assertTrue(row.getLastPlan().missing.stream().anyMatch(g -> BRONZE_INGOT.equals(g.item) && g.missingCount == 1));
        queue.replanAll(stock, List.of(hammer), source);
        assertTrue(row.getLastPlan().success);
        assertEquals(machine.recipeId, row.getLastPlan().rootTree.recipe.recipeId);
    }

    @Test
    void disabledRecipeOverridesPinsUntilRestoredAndIsIsolatedByWorld(@TempDir Path tmp) {
        ProductionQueue queue = new ProductionQueue();
        java.io.File world = tmp.resolve("world.json").toFile();
        queue.useSuccessfulRecipeWorld(world);
        IRecipeSource source = plateRecipes();
        RecipeStep machine = source.findRecipesProducing(BRONZE_PLATE).get(0);
        RecipeStep hand = source.findRecipesProducing(BRONZE_PLATE).get(1);
        String pin = PinnedRecipeSpec.encode(machine);
        queue.pinRecipe(BRONZE_PLATE, pin); // 显式保存旧版钉选；下单本身不再写入全局设置。
        queue.addNewEntryWithPinnedRecipe(BRONZE_PLATE, null, 2, pin);
        ProductionQueue.QueueEntry row = queue.getSelectedEntry();
        row.setRoutePin(BRONZE_PLATE, PinnedRecipeSpec.encodeIndexedChoice(machine));
        List<WorldStation> stations = List.of(WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Table"),
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), machine.machineId, "Hammer", 1, 102, -1));
        Map<ItemKey, Integer> stock = Map.of(BRONZE_INGOT, 4, GT_HAMMER, 1);
        queue.replanAll(stock, stations, source);
        assertEquals(machine, row.getLastPlan().rootTree.recipe);
        long revision = queue.disabledRevision();
        queue.disableRecipe(row.getLastPlan().rootTree.recipe);
        assertEquals(revision, queue.disabledRevision(), "Patterns must be removed before disabling their recipe");
        assertTrue(queue.unpinRecipe(BRONZE_PLATE.canonicalKey()));
        queue.disableRecipe(machine);
        assertTrue(queue.disabledRevision() > revision);
        // A previously disabled recipe may later arrive via an NEI heart. Restore reactivates the choice.
        queue.replaceNeiFavorites(Map.of(BRONZE_PLATE.canonicalKey(), pin));
        assertNull(row.getLastPlan());
        assertTrue(queue.getEffectivePinnedRecipes(row).isEmpty());
        assertTrue(queue.getEffectivePinnedRecipes(BRONZE_PLATE, 2).isEmpty());
        queue.replanAll(stock, stations, source);
        assertTrue(row.getLastPlan().success);
        assertEquals(hand, row.getLastPlan().rootTree.recipe);
        queue.useSuccessfulRecipeWorld(tmp.resolve("other.json").toFile());
        assertTrue(queue.disabledRecipes().entries().isEmpty());
        queue.useSuccessfulRecipeWorld(world);
        assertTrue(queue.disabledRecipes().contains(machine));
        assertFalse(queue.disabledRecipes().contains(hand));
        queue.restoreRecipe(machine.successfulRouteSignature());
        assertEquals(pin, queue.getEffectivePinnedRecipes(BRONZE_PLATE, 2).get(BRONZE_PLATE.canonicalKey()));
        queue.replanAll(stock, stations, source);
        assertEquals(machine.machineId, row.getLastPlan().rootTree.recipe.machineId);
        ProductionQueue reload = new ProductionQueue();
        reload.useSuccessfulRecipeWorld(world);
        assertTrue(reload.disabledRecipes().entries().isEmpty());
    }

    @Test
    void bulkOrdersOptimizeUntilPlayerFavoritesTheHandRecipe(@TempDir Path tmp) {
        ProductionQueue queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(tmp.resolve("craft-routes.json").toFile());
        IRecipeSource source = plateRecipes();
        RecipeStep byHand = source.findRecipesProducing(BRONZE_PLATE).get(1);
        queue.rememberSuccessfulRoute(BRONZE_PLATE, Map.of(
                BRONZE_PLATE.canonicalKey(), PinnedRecipeSpec.encodeSuccessfulChoice(byHand)));
        assertTrue(queue.getEffectivePinnedRecipes(BRONZE_PLATE, 1).isEmpty());
        assertTrue(queue.getEffectivePinnedRecipes(BRONZE_INGOT, 64).isEmpty());
        assertTrue(queue.getPinnedRecipes().isEmpty());

        queue.addOrIncrement(BRONZE_PLATE, null, 4);
        List<WorldStation> stations = List.of(WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Table"),
                WorldStation.gtMachine(new BlockPos3(1, 64, 0), "gt.recipe.hammer", "Hammer", 1, 102, -1));
        Map<ItemKey, Integer> stock = Map.of(BRONZE_INGOT, 6, GT_HAMMER, 1);
        queue.replanAll(stock, stations, source);
        assertTrue(queue.getSelectedEntry().getLastPlan().success);
        assertEquals("gt.recipe.hammer", queue.getSelectedEntry().getLastPlan().stages.get(0).recipe.machineId);
        queue.replaceNeiFavorites(Map.of(BRONZE_PLATE.canonicalKey(), PinnedRecipeSpec.encodeSuccessfulChoice(byHand)));
        queue.replanAll(stock, stations, source);
        ProductionPlan blocked = queue.getSelectedEntry().getLastPlan();
        assertFalse(blocked.success, "6 个锭够锻造 4 块板，但不能偷偷换掉已验证的手工路线");
        assertEquals(byHand.recipeId, blocked.rootTree.recipe.recipeId);
        assertTrue(blocked.missing.stream().anyMatch(m -> m.item.equals(BRONZE_INGOT) && m.missingCount == 2));

        queue.replanAll(Map.of(BRONZE_INGOT, 8, GT_HAMMER, 1), stations, source);
        assertEquals(byHand.recipeId, queue.getSelectedEntry().getLastPlan().stages.get(0).recipe.recipeId);
        queue.replaceNeiFavorites(Map.of());
        queue.forgetSuccessfulRoute(BRONZE_PLATE);
        queue.replanAll(stock, stations, source);
        assertTrue(queue.getSelectedEntry().getLastPlan().success);
        assertEquals("gt.recipe.hammer", queue.getSelectedEntry().getLastPlan().stages.get(0).recipe.machineId);
    }

    @Test
    void manualChoiceOverridesLearnedComponentsAndRoot(@TempDir Path tmp) {
        ProductionQueue queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(tmp.resolve("craft-routes.json").toFile());
        List<RecipeStep> recipes = plateRecipes().findRecipesProducing(BRONZE_PLATE);
        String learned = PinnedRecipeSpec.encodeSuccessfulChoice(recipes.get(0));
        String alternate = PinnedRecipeSpec.encodeIndexedChoice(recipes.get(1));
        ItemKey wildcardIngot = ItemKey.of(BRONZE_INGOT.registryId, ItemKey.WILDCARD_META);
        queue.rememberSuccessfulRoute(BRONZE_PLATE, Map.of(
                BRONZE_PLATE.canonicalKey(), learned, BRONZE_INGOT.canonicalKey(), "furnace||ingot||iron||exact-id"));
        queue.addOrIncrement(BRONZE_PLATE, null, 8);
        ProductionQueue.QueueEntry entry = queue.getSelectedEntry();
        queue.pinRecipe(wildcardIngot, "chosen-smelting");
        assertEquals("chosen-smelting", ProductionQueue.lookupPinnedValue(queue.getEffectivePinnedRecipes(entry), BRONZE_INGOT));
        assertNull(ProductionQueue.lookupPinnedValue(queue.getEffectivePinnedRecipes(entry), BRONZE_PLATE));

        queue.unpinRecipe(wildcardIngot.canonicalKey());
        entry.setRoutePin(BRONZE_PLATE, PinnedRecipeSpec.encode(recipes.get(0)));
        assertFalse(queue.getEffectivePinnedRecipes(entry).containsKey(BRONZE_INGOT.canonicalKey()));
        entry.setRoutePin(BRONZE_PLATE, alternate);
        Map<String, String> effective = queue.getEffectivePinnedRecipes(entry);
        assertEquals(alternate, effective.get(BRONZE_PLATE.canonicalKey()));
        assertFalse(effective.containsKey(BRONZE_INGOT.canonicalKey()), "成品换方后释放旧路线的子件");
    }

    @Test
    void learnedBatchRecipeSurvivesIndexReordering() {
        RecipeStep original = plateRecipes().findRecipesProducing(BRONZE_PLATE).get(1);
        RecipeStep reordered = new RecipeStep("craft:25:plate", original.kind, original.machineId,
                0, -1, 1, original.inputs, original.craftingGrid, original.shaped, BRONZE_PLATE, 1, List.of());
        RecipeStep replaced = new RecipeStep(original.recipeId, original.kind, original.machineId,
                0, -1, 1, List.of(IngredientSpec.consumed(BRONZE_INGOT, 1)), original.craftingGrid,
                original.shaped, BRONZE_PLATE, 1, List.of());
        String pin = PinnedRecipeSpec.encodeSuccessfulChoice(original);
        assertFalse(PinnedRecipeSpec.matchesExactRecipe(replaced, pin));
        assertTrue(PinnedRecipeSpec.sameSuccessfulRecipe(pin, PinnedRecipeSpec.encodeSuccessfulChoice(reordered)));
        Map<String, String> pins = Map.of(BRONZE_PLATE.canonicalKey(), pin);
        List<WorldStation> stations = List.of(WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Table"));
        Map<ItemKey, Integer> stock = Map.of(BRONZE_INGOT, 8, GT_HAMMER, 1);
        ProductionPlan result = ProductionPlanner.plan(BRONZE_PLATE, 4, true, stock, stations,
                key -> BRONZE_PLATE.equals(key) ? List.of(replaced, reordered) : List.of(), pins);
        assertTrue(result.success, result.summary);
        assertEquals(reordered.recipeId, result.stages.get(0).recipe.recipeId);
        ProductionPlan missing = ProductionPlanner.plan(BRONZE_PLATE, 4, true, stock, stations,
                key -> BRONZE_PLATE.equals(key) ? List.of(replaced) : List.of(), pins);
        assertFalse(missing.success);
    }

    @Test
    void failedPlanStillProducesDiagnosticTreeHighlightingMissingLeaves() {
        Map<ItemKey, Integer> emptyStock = Collections.emptyMap();
        List<WorldStation> stations = Collections.singletonList(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Crafting Station")
        );

        ProductionPlan plan = ProductionPlanner.plan(BRONZE_PLATE, 2, emptyStock, stations, plateRecipes());
        assertFalse(plan.success);
        assertNotNull(plan.rootTree, "Failed plan must still include diagnostic RecipeTreeNode for RTS GUI");
        assertTrue(plan.rootTree.missing);
        assertFalse(plan.rootTree.children.isEmpty());
        boolean sawMissingLeaf = plan.rootTree.children.stream().anyMatch(c -> c.missing);
        assertTrue(sawMissingLeaf, "Diagnostic tree should flag missing base ingredients/tools in red");
    }

    @Test
    void resolvesWildcardMetaOreDictIntermediatesLikePlankWood() {
        ItemKey oakLog = ItemKey.of("minecraft:log", 0, "Oak Log");
        ItemKey oakPlank = ItemKey.of("minecraft:planks", 0, "Oak Planks");
        ItemKey anyPlank = ItemKey.of("minecraft:planks", ItemKey.WILDCARD_META, "Any Planks");
        ItemKey chest = ItemKey.of("minecraft:chest", 0, "Chest");

        List<RecipeStep> plankRecs = Collections.singletonList(new RecipeStep(
                "craft:oak_plank", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(oakLog, 1)),
                Collections.emptyList(), false, oakPlank, 4, Collections.emptyList()
        ));
        List<RecipeStep> chestRecs = Collections.singletonList(new RecipeStep(
                "craft:chest", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(anyPlank, 8)),
                Collections.emptyList(), true, chest, 1, Collections.emptyList()
        ));

        IRecipeSource src = target -> {
            if (oakPlank.matches(target)) return plankRecs;
            if (chest.matches(target)) return chestRecs;
            return Collections.emptyList();
        };

        Map<ItemKey, Integer> stock = Collections.singletonMap(oakLog, 2);
        List<WorldStation> stations = Collections.singletonList(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Crafting Table")
        );

        ProductionPlan plan = ProductionPlanner.plan(chest, 1, stock, stations, src);
        assertTrue(plan.success, "Must recursively produce wildcard-meta OreDict plankWood from Oak Log: " + plan.summary);
        assertEquals(2, plan.stages.size());
        assertEquals(oakPlank, plan.stages.get(0).recipe.primaryOutput);
        assertEquals(chest, plan.stages.get(1).recipe.primaryOutput);
    }
}
