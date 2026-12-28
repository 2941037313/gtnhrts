package com.gtnhrts;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ReachabilityMap;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 覆盖配方钉选（{@code [R]} 本单配方 / {@code [S]} 合成树节点）与同种类矿辞优先工作流的纯无头回归测试套件：
 * 包括同机器多卡位配方（网格原料与编程电路号）消歧、严格禁止静默回退至未钉选配方、缺失诊断配方树实时重规划与回队列恢复、
 * GT 工具材质钉选覆盖、矿辞备选优先、匠魂/流体键名对称查询，以及同木种栅栏/床合成一致性校验。
 */
public class RecipePinningRegressionTest {

    private static final class MapRecipeSource implements IRecipeSource {
        private final Map<String, List<RecipeStep>> byReg = new HashMap<>();
        /** 可选挂载的预编译可达性传播图，用于无头复现多态矿辞（80+ 木种）的真实深度传播。 */
        private InGameRecipeSource.CompiledReachabilityGraph reachGraph;

        void add(RecipeStep step) {
            byReg.computeIfAbsent(step.primaryOutput.registryId, k -> new ArrayList<>()).add(step);
        }

        /** 绑定预编译可达性图以便测试与游戏内完全一致的固有合成深度计算。 */
        void setReachGraph(InGameRecipeSource.CompiledReachabilityGraph reachGraph) {
            this.reachGraph = reachGraph;
        }

        /** 若挂载了预编译可达性图则按真实库存执行前向传播，否则退回接口默认实现。 */
        @Override
        public ReachabilityMap computeReachability(Map<ItemKey, Integer> initialStock, List<WorldStation> availableStations) {
            if (reachGraph != null) {
                return reachGraph.propagate(initialStock);
            }
            return IRecipeSource.super.computeReachability(initialStock, availableStations);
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

    @AfterEach
    void cleanupSingletonState() {
        ProductionQueue.get().clear();
        ProductionQueue.get().clearPinnedRecipes();
        ProductionQueue.get().clearLastDiagnosticPlan();
        ProductionQueue.get().clearPendingResolution();
        RtsI18n.setLanguageOverrideForTest(null);
    }

    @Test
    void cauldronCardPinsExactDustAndLeavesWaterToTheStation() {
        String machine = "gt.recipe.cauldron";
        ItemKey redstone = ItemKey.of("minecraft:redstone");
        ItemKey impure = ItemKey.of("gregtech:gt.metaitem.01", 1101, "含杂红石粉");
        ItemKey pure = ItemKey.of("gregtech:gt.metaitem.01", 2101, "纯净红石粉");
        RecipeStep a = new RecipeStep("gt:wash:0", RecipeStep.Kind.CAULDRON_WASH, machine, 0, -1, 10,
                List.of(IngredientSpec.consumed(impure, 1)), List.of(), false, redstone, 1, List.of());
        RecipeStep b = new RecipeStep("gt:wash:1", RecipeStep.Kind.CAULDRON_WASH, machine, 0, -1, 10,
                List.of(IngredientSpec.consumed(pure, 1)), List.of(), false, redstone, 1, List.of());
        List<RecipeStep> candidates = List.of(a, b);
        PinnedRecipeSpec.SlotInput water = PinnedRecipeSpec.SlotInput.single(ItemKey.fluid("water"), 333);
        PinnedRecipeSpec.SlotInput first = PinnedRecipeSpec.SlotInput.single(impure, 1);
        PinnedRecipeSpec.SlotInput second = PinnedRecipeSpec.SlotInput.single(pure, 1);
        assertSame(a, PinnedRecipeSpec.findBestMatchingStep(candidates, machine, -1, List.of(first, water)));
        assertSame(a, PinnedRecipeSpec.findBestMatchingStep(candidates, machine, -1, List.of(first)));
        List<PinnedRecipeSpec.SlotInput> card = List.of(water, second);
        RecipeStep selected = PinnedRecipeSpec.findBestMatchingStep(candidates, machine, -1, card);
        assertSame(b, selected);
        String pin = PinnedRecipeSpec.encodeWithFocusedInputs(selected, card);
        assertTrue(PinnedRecipeSpec.matchesExactRecipe(b, pin));
        assertFalse(PinnedRecipeSpec.matchesExactRecipe(a, pin));
        ProductionQueue queue = new ProductionQueue();
        queue.addOrIncrement(redstone, null, 1);
        queue.pinRecipeResolution(redstone, redstone, pin, null);
        queue.replanAll(Map.of(impure, 1, pure, 1), List.of(WorldStation.cauldron(new BlockPos3(1, 64, 0))),
                target -> target.equals(redstone) ? candidates : List.of());
        ProductionPlan plan = queue.getSelectedEntry().getLastPlan();
        assertTrue(plan.success, plan.summary);
        assertEquals(Map.of(pure, 1), plan.stages.get(0).consumedInputs);
        assertNull(PinnedRecipeSpec.findBestMatchingStep(candidates, machine, -1,
                List.of(first, PinnedRecipeSpec.SlotInput.single(ItemKey.fluid("lava"), 333))));
        assertNull(PinnedRecipeSpec.findBestMatchingStep(candidates, machine, -1,
                List.of(PinnedRecipeSpec.SlotInput.single(impure, 2), water)));
        RecipeStep washer = new RecipeStep("gt:washer:0", RecipeStep.Kind.GT_MACHINE, "gt.recipe.orewasher",
                1, -1, 10, List.of(IngredientSpec.consumed(impure, 1)), List.of(), false, redstone, 1, List.of());
        assertNull(PinnedRecipeSpec.findBestMatchingStep(List.of(washer), washer.machineId, -1, List.of(first, water)));
    }

    @Test
    void removedCardAndReusedIndexCannotRunAnotherRecipe() {
        ItemKey castIron = ItemKey.of("test:cast_iron_ingot");
        ItemKey iron = ItemKey.of("minecraft:iron_ingot");
        ItemKey scrap = ItemKey.of("test:scrap");
        String recipeId = "craft:4:test:cast_iron_ingot";
        String machine = "vanilla:crafting_table";
        RecipeStep removed = new RecipeStep(recipeId, RecipeStep.Kind.CRAFTING_2X2, machine,
                0, -1, 1, List.of(IngredientSpec.consumed(iron, 2)), List.of(), false, castIron, 1, List.of());
        RecipeStep replacement = new RecipeStep(recipeId, removed.kind, machine,
                0, -1, 1, List.of(IngredientSpec.consumed(scrap, 1)), List.of(), false, castIron, 1, List.of());
        List<PinnedRecipeSpec.SlotInput> card = List.of(PinnedRecipeSpec.SlotInput.single(iron, 2));
        assertNull(PinnedRecipeSpec.findBestMatchingStep(List.of(replacement), machine, -1, card));
        assertNull(PinnedRecipeSpec.findBestMatchingStep(List.of(removed), machine, -1,
                List.of(PinnedRecipeSpec.SlotInput.single(iron, 1))));
        assertNull(PinnedRecipeSpec.findBestMatchingStep(List.of(removed), machine, 3, card));
        IRecipeSource current = key -> castIron.equals(key) ? List.of(replacement) : List.of();
        for (String pin : List.of(PinnedRecipeSpec.encodeIndexedChoice(removed),
                PinnedRecipeSpec.encodeWithFocusedInputs(removed, card),
                PinnedRecipeSpec.encode(machine, recipeId, "", PinnedRecipeSpec.computeInputSignature(removed)),
                PinnedRecipeSpec.encode(machine, recipeId, "", "exact-id"), recipeId, "gt.recipe.bender")) {
            ProductionPlan plan = ProductionPlanner.plan(castIron, 1, true, Map.of(scrap, 4), List.of(), current,
                    Map.of(castIron.canonicalKey(), pin));
            assertFalse(plan.success, pin);
            assertTrue(plan.stages.isEmpty());
            assertTrue(plan.hasUnavailableOutputRecipe(), pin);
            assertNull(plan.rootTree.recipe);
        }
        RecipeStep moved = new RecipeStep("craft:75:test:cast_iron_ingot", removed.kind, machine,
                0, -1, 1, removed.inputs, List.of(), false, castIron, 1, List.of());
        assertTrue(PinnedRecipeSpec.matchesExactRecipe(moved, PinnedRecipeSpec.encodeIndexedChoice(removed)));
        assertTrue(PinnedRecipeSpec.matchesExactRecipe(moved, PinnedRecipeSpec.encodeWithFocusedInputs(removed, card)));
    }

    @Test
    void sameMachineRecipesDisambiguateByExactCardInputsAndCircuit() {
        ItemKey planks = ItemKey.of("minecraft:planks", 0, "橡木木板");
        ItemKey cobble = ItemKey.of("minecraft:cobblestone", 0, "圆石");
        ItemKey redstone = ItemKey.of("minecraft:redstone", 0, "红石粉");
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "铁锭");
        ItemKey steelIngot = ItemKey.of("gregtech:gt.metaitem.01", 11305, "钢锭");
        ItemKey piston = ItemKey.of("minecraft:piston", 0, "活塞");

        List<IngredientSpec> ironGrid = Arrays.asList(
                IngredientSpec.consumed(planks, 1), IngredientSpec.consumed(planks, 1), IngredientSpec.consumed(planks, 1),
                IngredientSpec.consumed(cobble, 1), IngredientSpec.consumed(ironIngot, 1), IngredientSpec.consumed(cobble, 1),
                IngredientSpec.consumed(cobble, 1), IngredientSpec.consumed(redstone, 1), IngredientSpec.consumed(cobble, 1));
        List<IngredientSpec> steelGrid = Arrays.asList(
                IngredientSpec.consumed(planks, 1), IngredientSpec.consumed(planks, 1), IngredientSpec.consumed(planks, 1),
                IngredientSpec.consumed(cobble, 1), IngredientSpec.consumed(steelIngot, 1), IngredientSpec.consumed(cobble, 1),
                IngredientSpec.consumed(cobble, 1), IngredientSpec.consumed(redstone, 1), IngredientSpec.consumed(cobble, 1));

        RecipeStep pistonIron = new RecipeStep(
                "craft:0:minecraft:piston@0", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 20,
                Arrays.asList(IngredientSpec.consumed(planks, 3), IngredientSpec.consumed(cobble, 4),
                        IngredientSpec.consumed(ironIngot, 1), IngredientSpec.consumed(redstone, 1)),
                ironGrid, true, piston, 1, Collections.emptyList());
        RecipeStep pistonSteel = new RecipeStep(
                "craft:1:minecraft:piston@0", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 20,
                Arrays.asList(IngredientSpec.consumed(planks, 3), IngredientSpec.consumed(cobble, 4),
                        IngredientSpec.consumed(steelIngot, 1), IngredientSpec.consumed(redstone, 1)),
                steelGrid, true, piston, 2, Collections.emptyList());

        MapRecipeSource src = new MapRecipeSource();
        src.add(pistonIron);
        src.add(pistonSteel);

        // Simulate NEI 9-slot crafting grid on the Iron Piston card vs Steel Piston card
        List<PinnedRecipeSpec.SlotInput> neiIronSlots = Arrays.asList(
                PinnedRecipeSpec.SlotInput.single(planks, 1), PinnedRecipeSpec.SlotInput.single(planks, 1), PinnedRecipeSpec.SlotInput.single(planks, 1),
                PinnedRecipeSpec.SlotInput.single(cobble, 1), PinnedRecipeSpec.SlotInput.single(ironIngot, 1), PinnedRecipeSpec.SlotInput.single(cobble, 1),
                PinnedRecipeSpec.SlotInput.single(cobble, 1), PinnedRecipeSpec.SlotInput.single(redstone, 1), PinnedRecipeSpec.SlotInput.single(cobble, 1));
        RecipeStep matchedIron = PinnedRecipeSpec.findBestMatchingStep(
                src.findRecipesProducing(piston), "vanilla:crafting_table", -1, neiIronSlots);
        assertEquals("craft:0:minecraft:piston@0", matchedIron.recipeId);

        List<PinnedRecipeSpec.SlotInput> neiSteelSlots = Arrays.asList(
                PinnedRecipeSpec.SlotInput.single(planks, 1), PinnedRecipeSpec.SlotInput.single(planks, 1), PinnedRecipeSpec.SlotInput.single(planks, 1),
                PinnedRecipeSpec.SlotInput.single(cobble, 1), PinnedRecipeSpec.SlotInput.single(steelIngot, 1), PinnedRecipeSpec.SlotInput.single(cobble, 1),
                PinnedRecipeSpec.SlotInput.single(cobble, 1), PinnedRecipeSpec.SlotInput.single(redstone, 1), PinnedRecipeSpec.SlotInput.single(cobble, 1));
        RecipeStep matchedSteel = PinnedRecipeSpec.findBestMatchingStep(
                src.findRecipesProducing(piston), "vanilla:crafting_table", -1, neiSteelSlots);
        assertEquals("craft:1:minecraft:piston@0", matchedSteel.recipeId);

        WorldStation table = new WorldStation(new BlockPos3(2, 64, 2), StationType.CRAFTING_STATION,
                "vanilla:crafting_table", "工作台", 0, -1, -1);
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(planks, 16);
        stock.put(cobble, 16);
        stock.put(redstone, 8);
        stock.put(ironIngot, 8);
        stock.put(steelIngot, 8);

        // Pin Iron Piston specifically (even though Steel Piston yields 2 per craft!)
        String ironPin = PinnedRecipeSpec.encode(matchedIron);
        ProductionPlan planIron = ProductionPlanner.plan(piston, 1, true, stock,
                Collections.singletonList(table), src,
                Collections.singletonMap(piston.canonicalKey(), ironPin));
        assertTrue(planIron.success);
        assertEquals("craft:0:minecraft:piston@0", planIron.stages.get(0).recipe.recipeId,
                "Pinning Iron Piston card must not pick Steel Piston on the same Crafting Table");

        // Pin Steel Piston specifically
        String steelPin = PinnedRecipeSpec.encode(matchedSteel);
        ProductionPlan planSteel = ProductionPlanner.plan(piston, 1, true, stock,
                Collections.singletonList(table), src,
                Collections.singletonMap(piston.canonicalKey(), steelPin));
        assertTrue(planSteel.success);
        assertEquals("craft:1:minecraft:piston@0", planSteel.stages.get(0).recipe.recipeId);

        // Same-machine GT Circuit Assembler: Soldering Alloy (72L) vs Tin (144L) vs Lead (288L) + Programmed Circuit
        ItemKey board = ItemKey.of("gregtech:gt.metaitem.01", 32710, "电路板");
        ItemKey solder = ItemKey.fluid("molten.solderingalloy", "熔融焊锡合金");
        ItemKey tin = ItemKey.fluid("molten.tin", "熔融锡");
        ItemKey circuit = ItemKey.of("gregtech:gt.metaitem.01", 32700, "电子电路");

        RecipeStep casmSolder = new RecipeStep(
                "gt:gt.recipe.cassembler:0:" + circuit.canonicalKey(),
                RecipeStep.Kind.GT_MACHINE, "gt.recipe.cassembler", 1, 1, 200,
                Arrays.asList(IngredientSpec.circuit(1), IngredientSpec.consumed(board, 1), IngredientSpec.consumed(solder, 72)),
                Collections.emptyList(), false, circuit, 1, Collections.emptyList());
        RecipeStep casmTin = new RecipeStep(
                "gt:gt.recipe.cassembler:1:" + circuit.canonicalKey(),
                RecipeStep.Kind.GT_MACHINE, "gt.recipe.cassembler", 1, 1, 200,
                Arrays.asList(IngredientSpec.circuit(1), IngredientSpec.consumed(board, 1), IngredientSpec.consumed(tin, 144)),
                Collections.emptyList(), false, circuit, 1, Collections.emptyList());
        RecipeStep casmTinC2 = new RecipeStep(
                "gt:gt.recipe.cassembler:2:" + circuit.canonicalKey(),
                RecipeStep.Kind.GT_MACHINE, "gt.recipe.cassembler", 1, 2, 200,
                Arrays.asList(IngredientSpec.circuit(2), IngredientSpec.consumed(board, 1), IngredientSpec.consumed(tin, 144)),
                Collections.emptyList(), false, circuit, 2, Collections.emptyList());

        src.add(casmSolder);
        src.add(casmTin);
        src.add(casmTinC2);

        RecipeStep matchedTinC1 = PinnedRecipeSpec.findBestMatchingStep(
                src.findRecipesProducing(circuit), "gt.recipe.cassembler", 1,
                Arrays.asList(PinnedRecipeSpec.SlotInput.single(board, 1), PinnedRecipeSpec.SlotInput.single(tin, 144)));
        assertEquals(casmTin.recipeId, matchedTinC1.recipeId);

        WorldStation casmStation = new WorldStation(new BlockPos3(4, 64, 4), StationType.GT_SINGLEBLOCK,
                "gt.recipe.cassembler", "低压电路组装机", 1, 1180, -1);
        stock.put(board, 8);
        stock.put(solder, 1000);
        stock.put(tin, 1000);

        String tinPin = PinnedRecipeSpec.encode(matchedTinC1);
        ProductionPlan planTin = ProductionPlanner.plan(circuit, 1, true, stock,
                Collections.singletonList(casmStation), src,
                Collections.singletonMap(circuit.canonicalKey(), tinPin));
        assertTrue(planTin.success);
        assertEquals(casmTin.recipeId, planTin.stages.get(0).recipe.recipeId,
                "Pinning Molten Tin C#1 card must not pick Soldering Alloy or C#2 card on the same Circuit Assembler");
    }

    @Test
    void strictPinNeverSilentlyFallsBackToUnpinnedRecipeWhenMachineOrInputMissing() {
        ItemKey ingot = ItemKey.of("gregtech:gt.metaitem.01", 11300, "青铜锭");
        ItemKey file = ItemKey.of("gregtech:gt.metatool.01", 18, "青铜锉");
        ItemKey rod = ItemKey.of("gregtech:gt.metaitem.01", 23300, "青铜杆");

        RecipeStep craftRod = new RecipeStep(
                "craft:0:" + rod.canonicalKey(), RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 20,
                Arrays.asList(IngredientSpec.tool(Collections.singletonList(file), "锉"), IngredientSpec.consumed(ingot, 1)),
                Collections.emptyList(), true, rod, 1, Collections.emptyList());
        RecipeStep extrudeRod = new RecipeStep(
                "gt:gt.recipe.extruder:0:" + rod.canonicalKey(), RecipeStep.Kind.GT_MACHINE, "gt.recipe.extruder",
                2, -1, 60,
                Collections.singletonList(IngredientSpec.consumed(ingot, 1)),
                Collections.emptyList(), false, rod, 2, Collections.emptyList());

        MapRecipeSource src = new MapRecipeSource();
        src.add(craftRod);
        src.add(extrudeRod);

        WorldStation table = new WorldStation(new BlockPos3(1, 64, 1), StationType.CRAFTING_STATION,
                "vanilla:crafting_table", "工作台", 0, -1, -1);
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(ingot, 8);
        stock.put(file, 1);

        // User pins MV Extruder while ONLY Crafting Table exists in the world
        String extruderPin = PinnedRecipeSpec.encode(extrudeRod);
        ProductionPlan planMissingMachine = ProductionPlanner.plan(rod, 2, true, stock,
                Collections.singletonList(table), src,
                Collections.singletonMap(rod.canonicalKey(), extruderPin));

        assertFalse(planMissingMachine.success,
                "Must NOT silently fall back to Crafting Table when user explicitly pinned Extruder");
        assertNotNull(planMissingMachine.rootTree);
        assertEquals("gt.recipe.extruder", planMissingMachine.rootTree.recipe.machineId,
                "Diagnostic Recipe Tree must display the user-pinned Extruder recipe and its missing station");
        assertTrue(planMissingMachine.rootTree.missing);
    }

    @Test
    void diagnosticRecipeTreeReplansLiveOnPinAndRestoresToQueueWhenSatisfied() {
        ItemKey board = ItemKey.of("gregtech:gt.metaitem.01", 32710, "电路板");
        ItemKey wire = ItemKey.of("gregtech:gt.metaitem.01", 19000, "红合金导线");
        ItemKey solder = ItemKey.fluid("molten.solderingalloy", "熔融焊锡合金");
        ItemKey circuit = ItemKey.of("gregtech:gt.metaitem.01", 32700, "电子电路");

        RecipeStep casmStep = new RecipeStep(
                "gt:gt.recipe.cassembler:0:" + circuit.canonicalKey(), RecipeStep.Kind.GT_MACHINE, "gt.recipe.cassembler",
                1, -1, 200,
                Arrays.asList(IngredientSpec.consumed(board, 1), IngredientSpec.consumed(wire, 2), IngredientSpec.consumed(solder, 72)),
                Collections.emptyList(), false, circuit, 1, Collections.emptyList());
        RecipeStep tableStep = new RecipeStep(
                "craft:0:" + circuit.canonicalKey(), RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 20,
                Arrays.asList(IngredientSpec.consumed(board, 1), IngredientSpec.consumed(wire, 2)),
                Collections.emptyList(), true, circuit, 1, Collections.emptyList());

        MapRecipeSource src = new MapRecipeSource();
        src.add(casmStep);
        src.add(tableStep);

        WorldStation table = new WorldStation(new BlockPos3(1, 64, 1), StationType.CRAFTING_STATION,
                "vanilla:crafting_table", "工作台", 0, -1, -1);
        WorldStation casm = new WorldStation(new BlockPos3(3, 64, 1), StationType.GT_SINGLEBLOCK,
                "gt.recipe.cassembler", "低压电路组装机", 1, 1180, -1);
        List<WorldStation> stations = Arrays.asList(table, casm);

        // Step 1: Player initially pinned Circuit Assembler, lacking Soldering Alloy AND Wire -> removed from queue into lastDiagnosticEntry
        Map<ItemKey, Integer> stockMissingWireAndSolder = new LinkedHashMap<>();
        stockMissingWireAndSolder.put(board, 4);

        ProductionQueue q = ProductionQueue.get();
        int idx = q.addWithPinnedRecipe(circuit, null, 2, PinnedRecipeSpec.encode(casmStep));
        ProductionQueue.QueueEntry entry = q.getEntries().get(idx);
        ProductionPlan initialFail = ProductionPlanner.plan(
                circuit, 2, true, stockMissingWireAndSolder, stations, src, q.getEffectivePinnedRecipes(entry));
        assertFalse(initialFail.success);
        assertEquals("gt.recipe.cassembler", initialFail.rootTree.recipe.machineId);

        q.setLastDiagnosticPlan(entry, initialFail);
        q.remove(idx);
        assertTrue(q.isEmpty());
        assertNotNull(q.getLastDiagnosticEntry());

        // Step 2: Player clicks Electronic Circuit in Diagnostic Tree -> clicks [S] on Crafting Table in NEI (still missing Wire)
        String tablePin = PinnedRecipeSpec.encode(tableStep);
        q.pinRecipeResolution(circuit, circuit, tablePin, tablePin);
        assertEquals(tablePin, q.getEffectivePinnedRecipes(entry).get(circuit.canonicalKey()));
        assertFalse(q.getPinnedRecipes().containsKey(circuit.canonicalKey()));
        q.replanAll(stockMissingWireAndSolder, stations, src);

        assertNotNull(q.getLastDiagnosticEntry(), "Still missing wire so stays in diagnostic view");
        assertEquals("vanilla:crafting_table",
                q.getLastDiagnosticEntry().getLastPlan().rootTree.recipe.machineId,
                "Diagnostic tree must update IMMEDIATELY to Crafting Table after [S] pin!");

        // Step 3: Now wire is available -> replanAll succeeds and auto-restores entry into active queue!
        Map<ItemKey, Integer> stockWithWire = new LinkedHashMap<>(stockMissingWireAndSolder);
        stockWithWire.put(wire, 8);
        q.replanAll(stockWithWire, stations, src);

        assertNull(q.getLastDiagnosticEntry(), "Resolved diagnostic entry must clear once craftable");
        assertEquals(1, q.size(), "Resolved diagnostic entry must restore back into active queue");
        assertTrue(q.getSelectedEntry().getLastPlan().success);
        assertEquals("vanilla:crafting_table", q.getSelectedEntry().getLastPlan().stages.get(0).recipe.machineId);
    }

    @Test
    void explicitlyDeletedOrderCannotBeRestoredByReplanning() {
        ProductionQueue q = new ProductionQueue();
        ItemKey target = ItemKey.of("test:hammer");
        int first = q.addNewEntryWithPinnedRecipe(target, null, 1, null);
        int second = q.addNewEntryWithPinnedRecipe(target, null, 2, null);
        ProductionQueue.QueueEntry order = q.getEntries().get(first);
        ProductionQueue.QueueEntry other = q.getEntries().get(second);
        ProductionPlan failed = ProductionPlanner.plan(target, 1, true, Collections.emptyMap(),
                Collections.emptyList(), key -> Collections.emptyList());
        q.setLastDiagnosticPlan(order, failed);
        q.discardEntry(order.entryId);
        q.discardEntry(order.entryId); // 界面旧行晚到一次点击，也不能误删下一行。
        q.replanAll(Collections.emptyMap(), Collections.emptyList(), key -> Collections.emptyList());
        assertNull(q.getLastDiagnosticEntry());
        assertEquals(1, q.size());
        assertSame(other, q.getSelectedEntry());

        q.setLastDiagnosticPlan(other, failed);
        q.removeByEntryId(other.entryId); // 规划失败：只移出待执行列表，仍能查看诊断。
        assertNotNull(q.getLastDiagnosticEntry());
        q.beginRecipeResolution(target, null);
        q.clear(); // 即使待执行列表已经空了，清空仍应丢弃诊断。
        q.replanAll(Collections.emptyMap(), Collections.emptyList(), key -> Collections.emptyList());
        assertNull(q.getLastDiagnosticEntry());
        assertFalse(q.isResolvingRecipe());
        assertTrue(q.isEmpty());
    }

    @Test
    void toolPinOverridesBestMaterialHeuristicAndOreDictPinPrioritizesChosenAlternative() {
        // 1. GT Wrench with Iron (quality 250) vs Tungstensteel (quality 5000): pinning Iron overrides Tungstensteel!
        ItemKey ironPlate = ItemKey.of("gregtech:gt.metaitem.01", 17032, "铁板");
        ItemKey tsPlate = ItemKey.of("gregtech:gt.metaitem.01", 17316, "钨钢板");
        ItemKey wrench = ItemKey.of("gregtech:gt.metatool.01", 16, "扳手");

        RecipeStep ironWrench = new RecipeStep(
                "craft:wrench:iron", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 0, false, false, 10000, -1, 0, 20,
                Collections.singletonList(IngredientSpec.consumed(ironPlate, 6)),
                Collections.emptyList(), true, wrench, 1, Collections.emptyList(), 250);
        RecipeStep tsWrench = new RecipeStep(
                "craft:wrench:ts", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 0, false, false, 10000, -1, 0, 20,
                Collections.singletonList(IngredientSpec.consumed(tsPlate, 6)),
                Collections.emptyList(), true, wrench, 1, Collections.emptyList(), 5000);

        MapRecipeSource src = new MapRecipeSource();
        src.add(ironWrench);
        src.add(tsWrench);

        WorldStation table = new WorldStation(new BlockPos3(0, 64, 0), StationType.CRAFTING_STATION,
                "vanilla:crafting_table", "工作台", 0, -1, -1);
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(ironPlate, 12);
        stock.put(tsPlate, 12);

        ProductionPlan unpinned = ProductionPlanner.plan(wrench, 1, true, stock,
                Collections.singletonList(table), src, Collections.emptyMap());
        assertTrue(unpinned.success);
        assertEquals("craft:wrench:ts", unpinned.stages.get(0).recipe.recipeId,
                "Unpinned GT tool still selects best material in stock");

        ProductionPlan pinnedIron = ProductionPlanner.plan(wrench, 1, true, stock,
                Collections.singletonList(table), src,
                Collections.singletonMap(wrench.canonicalKey(), PinnedRecipeSpec.encode(ironWrench)));
        assertTrue(pinnedIron.success);
        assertEquals("craft:wrench:iron", pinnedIron.stages.get(0).recipe.recipeId,
                "Explicitly pinning Iron Wrench must override Tungstensteel heuristic!");

        // 2. OreDict plankWood alternative: pinning Spruce Planks@1 prioritizes Spruce over Oak Planks@0
        ItemKey oakLog = ItemKey.of("minecraft:log", 0, "橡木原木");
        ItemKey spruceLog = ItemKey.of("minecraft:log", 1, "云杉原木");
        ItemKey oakPlanks = ItemKey.of("minecraft:planks", 0, "橡木木板");
        ItemKey sprucePlanks = ItemKey.of("minecraft:planks", 1, "云杉木板");
        ItemKey chest = ItemKey.of("minecraft:chest", 0, "箱子");

        RecipeStep oakStep = new RecipeStep(
                "craft:oak_planks", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 10, Collections.singletonList(IngredientSpec.consumed(oakLog, 1)),
                Collections.emptyList(), false, oakPlanks, 4, Collections.emptyList());
        RecipeStep spruceStep = new RecipeStep(
                "craft:spruce_planks", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 10, Collections.singletonList(IngredientSpec.consumed(spruceLog, 1)),
                Collections.emptyList(), false, sprucePlanks, 4, Collections.emptyList());
        RecipeStep chestStep = new RecipeStep(
                "craft:chest", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 20, Collections.singletonList(
                        IngredientSpec.consumedAny(Arrays.asList(oakPlanks, sprucePlanks), 8, "木板")),
                Collections.emptyList(), true, chest, 1, Collections.emptyList());

        src.add(oakStep);
        src.add(spruceStep);
        src.add(chestStep);
        stock.put(oakLog, 8);
        stock.put(spruceLog, 8);

        ProductionPlan chestSprucePinned = ProductionPlanner.plan(chest, 1, true, stock,
                Collections.singletonList(table), src,
                Collections.singletonMap(sprucePlanks.canonicalKey(), PinnedRecipeSpec.encode(spruceStep)));
        assertTrue(chestSprucePinned.success);
        assertEquals("craft:spruce_planks", chestSprucePinned.stages.get(0).recipe.recipeId,
                "Pinning Spruce Planks must prioritize Spruce Planks over Oak Planks in plankWood OreDict slot");
    }

    @Test
    void tinkersHandlersFluidEquivalenceAndI18nPinSummaryFormatting() {
        assertEquals("tconstruct:casting_table", PinnedRecipeSpec.resolveMachineIdFromNames(
                "tconstruct.plugins.nei.RecipeHandlerCastingTable", "tconstruct.smeltery.casting.table", "fallback"));
        assertEquals("tconstruct:casting_basin", PinnedRecipeSpec.resolveMachineIdFromNames(
                "tconstruct.plugins.nei.RecipeHandlerCastingBasin", "tconstruct.smeltery.casting.basin", "fallback"));
        assertEquals("tconstruct:smeltery", PinnedRecipeSpec.resolveMachineIdFromNames(
                "tconstruct.plugins.nei.RecipeHandlerMelting", "tconstruct.smeltery.smeltery", "fallback"));
        assertEquals("tconstruct:smeltery", PinnedRecipeSpec.resolveMachineIdFromNames(
                "tconstruct.plugins.nei.RecipeHandlerAlloying", "tconstruct.smeltery.alloy", "fallback"));
        assertEquals("tconstruct:part_builder", PinnedRecipeSpec.resolveMachineIdFromNames(
                "tconstruct.plugins.nei.RecipeHandlerPartBuilder", "partbuilder", "fallback"));
        assertEquals("chisel:chisel", PinnedRecipeSpec.resolveMachineIdFromNames(
                "team.chisel.compat.nei.RecipeHandlerChisel", "chisel", "fallback"));

        assertTrue(PinnedRecipeSpec.isUnsupportedNonCraftingHandler(
                "com.kuba6000.mobsinfo.nei.MobHandlerInfernal", "mobsinfo", "com.kuba6000.mobsinfo.nei.MobHandlerInfernal"));
        assertTrue(PinnedRecipeSpec.isUnsupportedNonCraftingHandler(
                "enhancedlootbags.nei.LootBagHandler", "enhancedlootbags", "enhancedlootbags"));
        assertTrue(PinnedRecipeSpec.isUnsupportedNonCraftingHandler(
                "gregtech.nei.GTNEIDefaultHandler", "gt.recipe.fakeassemblyline", "gt.recipe.fakeassemblyline"));
        for (var id : List.of("gt.recipe.fakeAssemblylineProcess", "gt.recipe.researchStation",
                "gt.recipe.rockbreaker", "gt.recipe.treefarm", "kubatech.htgrrecipes")) {
            assertTrue(PinnedRecipeSpec.isUnsupportedNonCraftingHandler("GTNEIDefaultHandler", id, ""));
            assertTrue(PinnedRecipeSpec.isUnsupportedNonCraftingHandler("GTNEIDefaultHandler", "", id));
        }
        assertFalse(PinnedRecipeSpec.isUnsupportedNonCraftingHandler("", "", "gt.recipe.multiblockrockbreaker"));
        assertFalse(PinnedRecipeSpec.isUnsupportedNonCraftingHandler(
                "gregtech.nei.GTNEIDefaultHandler", "gt.recipe.fakecuttingsaw", "gt.recipe.fakecuttingsaw"));
        assertFalse(PinnedRecipeSpec.isUnsupportedNonCraftingHandler(
                "gregtech.nei.GTNEIDefaultHandler", "gt.recipe.cuttingsaw", "gt.recipe.cuttingsaw"));

        // Fluid <-> SmelteryFluid and Wildcard <-> Concrete pin lookup parity
        ItemKey ticIron = ItemKey.smelteryFluid("iron.molten", "熔融铁");
        ItemKey stdIron = ItemKey.fluid("iron.molten", "熔融铁");
        Map<String, String> pins = new LinkedHashMap<>();
        pins.put(stdIron.canonicalKey(), "tconstruct:smeltery||tic_melt:0:iron.molten");
        assertEquals("tconstruct:smeltery||tic_melt:0:iron.molten",
                ProductionQueue.lookupPinnedValue(pins, ticIron));

        ItemKey wildPlank = ItemKey.of("minecraft:planks", ItemKey.WILDCARD_META, "木板");
        ItemKey birchPlank = ItemKey.of("minecraft:planks", 2, "白桦木板");
        pins.put(wildPlank.canonicalKey(), "gt.recipe.cutter");
        assertEquals("gt.recipe.cutter", ProductionQueue.lookupPinnedValue(pins, birchPlank));

        // Localized RtsI18n.machineName & pinSummary strip internal || delimiters cleanly
        RtsI18n.setLanguageOverrideForTest("zh_CN");
        String encoded = PinnedRecipeSpec.encode(
                "vanilla:crafting_table", "craft:1:minecraft:piston@0", "钢锭 ×1 + 圆石 ×4", "C-1;sig");
        assertEquals("工作台", RtsI18n.machineName(encoded));
        assertEquals("工作台 · 钢锭 ×1 + 圆石 ×4", RtsI18n.pinSummary(encoded));

        RtsI18n.setLanguageOverrideForTest("en_US");
        assertEquals("Crafting Table", RtsI18n.machineName(encoded));
        assertEquals("Crafting Table · 钢锭 ×1 + 圆石 ×4", RtsI18n.pinSummary(encoded));
    }

    @Test
    void chestOrderUsesTheAssemblerCardEvenWithAFavoriteWorkbenchRecipe() {
        var chest = ItemKey.of("minecraft:chest");
        var plank = ItemKey.of("minecraft:planks");
        var table = new RecipeStep("craft:chest", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumed(plank, 8)), List.of(), false, chest, 1, List.of());
        var assembler = new RecipeStep("gt:chest", RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, -1, 40, List.of(IngredientSpec.consumed(plank, 8)), List.of(), false, chest, 1, List.of());
        var recipes = List.of(table, assembler);
        var selected = PinnedRecipeSpec.findBestMatchingStep(recipes, assembler.machineId, -1,
                List.of(PinnedRecipeSpec.SlotInput.single(plank, 8)));
        assertSame(assembler, selected);
        var queue = ProductionQueue.get();
        String favorite = PinnedRecipeSpec.encodeIndexedChoice(table);
        queue.pinRecipe(chest, favorite);
        queue.addOrIncrement(chest, null, 1);
        var previous = queue.getSelectedEntry();
        queue.addWithPinnedRecipe(chest, null, 1, PinnedRecipeSpec.encodeIndexedChoice(selected));
        var order = queue.getSelectedEntry();
        assertNotSame(previous, order);
        var workbench = WorldStation.craftingStation(new BlockPos3(1, 64, 0), "工作台");
        var machine = WorldStation.gtMachine(new BlockPos3(2, 64, 0), assembler.machineId, "组装机", 1, 1100, -1);
        IRecipeSource source = key -> chest.equals(key) ? recipes : List.of();
        queue.replanAll(Map.of(plank, 32), List.of(workbench, machine), source);
        assertTrue(previous.getLastPlan().success);
        assertTrue(order.getLastPlan().success);
        assertEquals(table.recipeId, previous.getLastPlan().stages.get(0).recipe.recipeId);
        assertEquals(assembler.recipeId, order.getLastPlan().stages.get(0).recipe.recipeId);
        assertEquals(favorite, queue.getPinnedRecipes().get(chest.canonicalKey()));
        assertNull(queue.recipeForRepeat(previous));
        assertEquals(PinnedRecipeSpec.encodeIndexedChoice(assembler), queue.recipeForRepeat(order));
        var missingMachine = ProductionPlanner.plan(chest, 1, true, Map.of(plank, 8), List.of(workbench),
                source, queue.getEffectivePinnedRecipes(order));
        assertFalse(missingMachine.success, "A missing assembler must not redirect the order to a workbench");
        assertTrue(order.hasRoutePin(chest));
        order.setRoutePin(chest, null);
        assertFalse(order.hasRoutePin(chest));
        assertNull(queue.recipeForRepeat(order));
        assertNull(order.getLastPlan());
        assertEquals(favorite, queue.getEffectivePinnedRecipes(order).get(chest.canonicalKey()));
    }

    @Test
    void itemOnlyOrdersStillChooseRecipesAccordingToStock() {
        ItemKey rainforestOakLog = ItemKey.of("gregtech:gt.blocklogs", 7, "雨林橡木");
        ItemKey vanillaOakLog = ItemKey.of("minecraft:log", 0, "橡木原木");
        ItemKey oakPlanks = ItemKey.of("minecraft:planks", 0, "橡木木板");

        RecipeStep fromRainforest = new RecipeStep(
                "craft:0:oak_planks_rainforest", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 10, Collections.singletonList(IngredientSpec.consumed(rainforestOakLog, 1)),
                Collections.emptyList(), false, oakPlanks, 2, Collections.emptyList());
        RecipeStep fromVanillaOak = new RecipeStep(
                "craft:1:oak_planks_vanilla", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 10, Collections.singletonList(IngredientSpec.consumed(vanillaOakLog, 1)),
                Collections.emptyList(), false, oakPlanks, 2, Collections.emptyList());

        MapRecipeSource src = new MapRecipeSource();
        src.add(fromRainforest);
        src.add(fromVanillaOak);

        ProductionQueue q = ProductionQueue.get();
        int idx = q.addOrIncrement(oakPlanks, null, 4);
        assertTrue(q.getPinnedRecipes().isEmpty());

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(vanillaOakLog, 4);
        ProductionPlan plan = ProductionPlanner.plan(
                oakPlanks, 4, true, stock, Collections.emptyList(), src,
                q.getEffectivePinnedRecipes(q.getEntries().get(idx)));
        assertTrue(plan.success, "Must craft Oak Planks directly from stocked Oak Logs without waiting for Rainforest Oak");
        assertEquals("craft:1:oak_planks_vanilla", plan.stages.get(0).recipe.recipeId);
    }

    /**
     * 验证多态木材矿辞（80 种木材，突破旧版 24 种截断上限）下的同木种库存优先与缺失横幅/诊断树 100% 一致性：
     * 1) 多态分类标签（{@code plankWood}/{@code logWood}/{@code fenceWood} 等）在深度 0 绝不跨品种污染等价种子；
     * 2) 当玩家已有充足樱花木板（第 75 号木种）与散落橡木原木/零散柳木木板时，合成白色床必须直接就地选用樱花木板合成樱花木栅栏；
     * 3) 当玩家仅有 15 块樱花木板（缺 6 块）且无原木时，诊断配方树必须继续锁定樱花木栅栏并精准提示缺樱花原木（绝不误退回橡木栅栏或去皮橡木，且缺失横幅每一项均存在于诊断树节点中）。
     */
    @Test
    void bedCraftsCherryFenceFromStockedCherryPlanksAndNeverEmitsPhantomWillowMissingBanner() {
        // 1. 多态矿辞分类标签绝不可在深度 0 将全部 80+ 种木材交叉播种为等价已有库存
        assertFalse(InGameRecipeSource.isEquivalenceSeedOreTag("plankWood"));
        assertFalse(InGameRecipeSource.isEquivalenceSeedOreTag("logWood"));
        assertFalse(InGameRecipeSource.isEquivalenceSeedOreTag("fenceWood"));
        assertFalse(InGameRecipeSource.isEquivalenceSeedOreTag("stickWood"));
        assertFalse(InGameRecipeSource.isEquivalenceSeedOreTag("slabWood"));
        assertFalse(InGameRecipeSource.isEquivalenceSeedOreTag("blockWool"));
        assertTrue(InGameRecipeSource.isEquivalenceSeedOreTag("ingotCopper"));
        assertTrue(InGameRecipeSource.isEquivalenceSeedOreTag("plateBronze"));
        assertTrue(InGameRecipeSource.isEquivalenceSeedOreTag("dustWood"));

        // 2. 构造 80 种木材（橡木=0、柳木=10、熔融木=11……樱花木=75，远超旧版 24 项候选截断阈值！）
        MapRecipeSource src = new MapRecipeSource();
        InGameRecipeSource.GraphBuilder gb = new InGameRecipeSource.GraphBuilder();
        List<ItemKey> allPlanks = new ArrayList<>();
        List<ItemKey> allFences = new ArrayList<>();
        List<String> plankCanonicalKeys = new ArrayList<>();
        List<String> fenceCanonicalKeys = new ArrayList<>();

        ItemKey stick = ItemKey.of("minecraft:stick", 0, "木棍");
        ItemKey wool = ItemKey.of("minecraft:wool", 0, "羊毛");
        ItemKey carpet = ItemKey.of("minecraft:carpet", 0, "地毯");
        ItemKey mallet = ItemKey.of("gregtech:gt.metatool.01", 14, "软锤");
        ItemKey whiteBed = ItemKey.of("minecraft:bed", 0, "白色床");

        ItemKey oakLog = null;
        ItemKey strippedOakLog = ItemKey.of("etfuturum:log_stripped", 0, "去皮橡木原木");
        ItemKey willowPlanks = null;
        ItemKey fusewoodPlanks = null;
        ItemKey cherryLog = null;
        ItemKey cherryPlanks = null;
        ItemKey cherryFence = null;

        for (int i = 0; i < 80; i++) {
            String regPrefix = (i == 0) ? "minecraft:" : (i == 75 ? "etfuturum:" : "extratrees:wood" + i + "_");
            String speciesName = (i == 0) ? "橡木" : (i == 10 ? "柳木" : (i == 11 ? "熔融木" : (i == 75 ? "樱花木" : "木材" + i)));
            ItemKey log = new ItemKey(regPrefix + "log", i == 75 ? 3 : 0, speciesName + "原木",
                    Collections.singleton("logWood"));
            ItemKey plank = new ItemKey(regPrefix + "planks", i == 75 ? 3 : 0, speciesName + "木板",
                    Collections.singleton("plankWood"));
            ItemKey fence = new ItemKey(regPrefix + "fence", i == 75 ? 3 : 0, speciesName + "栅栏",
                    Collections.singleton("fenceWood"));

            if (i == 0) oakLog = log;
            if (i == 10) willowPlanks = plank;
            if (i == 11) fusewoodPlanks = plank;
            if (i == 75) {
                cherryLog = log;
                cherryPlanks = plank;
                cherryFence = fence;
            }

            allPlanks.add(plank);
            allFences.add(fence);
            plankCanonicalKeys.add(plank.canonicalKey());
            fenceCanonicalKeys.add(fence.canonicalKey());

            if (i == 0) {
                // 将“去皮橡木原木 -> 橡木木板”故意注册在普通橡木原木之前，用于检验无库存时的诊断树平局择优不会误选去皮原木
                RecipeStep strippedStep = new RecipeStep(
                        "craft:stripped_oak_planks", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                        0, -1, 10, Collections.singletonList(IngredientSpec.consumed(strippedOakLog, 1)),
                        Collections.emptyList(), false, plank, 2, Collections.emptyList());
                src.add(strippedStep);
                gb.addRule(Collections.singletonList(new int[]{gb.intern(strippedOakLog.canonicalKey())}),
                        Collections.singletonList(gb.intern(plank.canonicalKey())));
            }

            RecipeStep logToPlank = new RecipeStep(
                    "craft:plank:" + i, RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                    0, -1, 10, Collections.singletonList(IngredientSpec.consumed(log, 1)),
                    Collections.emptyList(), false, plank, 2, Collections.emptyList());
            src.add(logToPlank);
            gb.addRule(Collections.singletonList(new int[]{gb.intern(log.canonicalKey())}),
                    Collections.singletonList(gb.intern(plank.canonicalKey())));
        }

        // 木棍配方：2x 任意木板 (plankWood) -> 2x 木棍
        RecipeStep stickStep = new RecipeStep(
                "craft:stick", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 10, Collections.singletonList(IngredientSpec.consumedAny(allPlanks, 2, "木板")),
                Collections.emptyList(), true, stick, 2, Collections.emptyList());
        src.add(stickStep);
        int[] plankToks = new int[allPlanks.size()];
        for (int i = 0; i < allPlanks.size(); i++) plankToks[i] = gb.intern(allPlanks.get(i).canonicalKey());
        gb.addRule(Collections.singletonList(plankToks), Collections.singletonList(gb.intern(stick.canonicalKey())));

        // GTNH 木栅栏配方：6x 木棍 + 3x 对应木种木板 -> 1x 对应木种栅栏
        for (int i = 0; i < 80; i++) {
            ItemKey plank = allPlanks.get(i);
            ItemKey fence = allFences.get(i);
            RecipeStep fenceStep = new RecipeStep(
                    "craft:fence:" + i, RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                    0, -1, 20,
                    Arrays.asList(IngredientSpec.consumed(stick, 6), IngredientSpec.consumed(plank, 3)),
                    Collections.emptyList(), true, fence, 1, Collections.emptyList());
            src.add(fenceStep);
            gb.addRule(Arrays.asList(
                            new int[]{gb.intern(stick.canonicalKey())},
                            new int[]{gb.intern(plank.canonicalKey())}),
                    Collections.singletonList(gb.intern(fence.canonicalKey())));
        }

        // 地毯配方：2x 羊毛 -> 1x 地毯
        RecipeStep carpetStep = new RecipeStep(
                "craft:carpet", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 10, Collections.singletonList(IngredientSpec.consumed(wool, 2)),
                Collections.emptyList(), true, carpet, 1, Collections.emptyList());
        src.add(carpetStep);
        gb.addRule(Collections.singletonList(new int[]{gb.intern(wool.canonicalKey())}),
                Collections.singletonList(gb.intern(carpet.canonicalKey())));

        // 白色床配方：软锤 + 3x 地毯 + 3x 任意木板 (ore:plankWood) + 2x 任意木栅栏 (ore:fenceWood)
        RecipeStep bedStep = new RecipeStep(
                "craft:white_bed", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 20,
                Arrays.asList(
                        IngredientSpec.tool(Collections.singletonList(mallet), "软锤"),
                        IngredientSpec.consumed(carpet, 3),
                        IngredientSpec.consumedAny(allPlanks, 3, "木板"),
                        IngredientSpec.consumedAny(allFences, 2, "木栅栏")),
                Collections.emptyList(), true, whiteBed, 1, Collections.emptyList());
        src.add(bedStep);
        int[] fenceToks = new int[allFences.size()];
        for (int i = 0; i < allFences.size(); i++) fenceToks[i] = gb.intern(allFences.get(i).canonicalKey());
        gb.addRule(Arrays.asList(
                        new int[]{gb.intern(mallet.canonicalKey())},
                        new int[]{gb.intern(carpet.canonicalKey())},
                        plankToks,
                        fenceToks),
                Collections.singletonList(gb.intern(whiteBed.canonicalKey())));

        InGameRecipeSource.CompiledReachabilityGraph compiled = gb.build("bed-sig");
        compiled.registerOreTagMembers("plankWood", plankCanonicalKeys);
        compiled.registerOreTagMembers("fenceWood", fenceCanonicalKeys);
        src.setReachGraph(compiled);

        WorldStation table = new WorldStation(new BlockPos3(1, 64, 1), StationType.CRAFTING_STATION,
                "vanilla:crafting_table", "工作台", 0, -1, -1);

        // 场景 A：玩家持有樱花木板 x24 + 羊毛 x6 + 软锤 x1，同时混有橡木原木 x10 以及各 1 块零散的柳木/熔融木木板
        Map<ItemKey, Integer> stockA = new LinkedHashMap<>();
        stockA.put(willowPlanks, 1);
        stockA.put(fusewoodPlanks, 1);
        stockA.put(oakLog, 10);
        stockA.put(cherryPlanks, 24);
        stockA.put(wool, 6);
        stockA.put(mallet, 1);

        ProductionPlan planOk = ProductionPlanner.plan(
                whiteBed, 1, true, stockA, Collections.singletonList(table), src, Collections.emptyMap());
        assertTrue(planOk.success,
                "White Bed must succeed directly using stocked Cherry Planks -> Cherry Fence, summary=" + planOk.summary);
        boolean craftedCherryFence = false;
        boolean craftedOakFence = false;
        for (ProductionPlan.PlannedStage st : planOk.stages) {
            if (cherryFence.equals(st.recipe.primaryOutput)) craftedCherryFence = true;
            if ("minecraft:fence".equals(st.recipe.primaryOutput.registryId)) craftedOakFence = true;
        }
        assertTrue(craftedCherryFence, "Planner must prioritize Cherry Fence matching existing Cherry Planks subtype");
        assertFalse(craftedOakFence, "Planner must not detour through raw Oak Logs -> Oak Planks -> Oak Fence");

        // 场景 B：玩家仅有 15 块樱花木板（总需求 21 块）且无任何原木 -> 诊断树必须继续锁定樱花木栅栏
        //         （绝不误跳回橡木栅栏 -> 去皮橡木原木！），且最终缺失横幅中的每一项物品都必须真实存在于诊断树 rootTree 中！
        Map<ItemKey, Integer> stockShort = new LinkedHashMap<>();
        stockShort.put(cherryPlanks, 15);
        stockShort.put(wool, 6);
        stockShort.put(mallet, 1);

        ProductionPlan planShort = ProductionPlanner.plan(
                whiteBed, 1, true, stockShort, Collections.singletonList(table), src, Collections.emptyMap());
        assertFalse(planShort.success);
        assertNotNull(planShort.rootTree);
        assertTrue(planShort.rootTree.missing);

        Set<String> treeItemKeys = new java.util.HashSet<>();
        collectNodeKeysForTest(planShort.rootTree, treeItemKeys);
        assertTrue(treeItemKeys.contains(cherryFence.canonicalKey()),
                "Diagnostic tree must choose Cherry Fence matching stocked Cherry Planks, got keys=" + treeItemKeys);
        assertFalse(treeItemKeys.contains("minecraft:fence@0"),
                "Diagnostic tree must not fall back to Oak Fence when Cherry Planks are in stock");
        assertFalse(treeItemKeys.contains(strippedOakLog.canonicalKey()),
                "Diagnostic tree must not report missing Stripped Oak Log");
        assertFalse(planShort.missing.isEmpty());
        assertEquals(cherryLog, planShort.missing.get(0).item,
                "Missing summary must point to Cherry Log shortfall for Cherry Planks, got: " + planShort.missing);
        for (ProductionPlan.MissingRequirement mr : planShort.missing) {
            assertTrue(treeItemKeys.contains(mr.item.canonicalKey()),
                    "Every item in Final Missing Banner must exist in the displayed Recipe Tree: " + mr.item);
        }
    }

    /** 递归收集诊断配方树中所有节点的规范物品键，用于断言缺失横幅与展示树节点 100% 一致。 */
    private static void collectNodeKeysForTest(RecipeTreeNode node, Set<String> out) {
        if (node == null) return;
        if (node.item != null) out.add(node.item.canonicalKey());
        if (node.children != null) {
            for (RecipeTreeNode ch : node.children) {
                collectNodeKeysForTest(ch, out);
            }
        }
    }

    @Test
    void cuttingCardPinsOnlyTheDisplayedCoolantOnTheExecutableMap() {
        String map = PinnedRecipeSpec.executableMap("gt.recipe.fakecuttingsaw");
        assertEquals("gt.recipe.cuttingsaw", map);
        ItemKey log = ItemKey.of("minecraft:log");
        ItemKey plank = ItemKey.of("minecraft:planks");
        ItemKey lubricant = ItemKey.fluid("lubricant");
        RecipeStep wet = new RecipeStep("water", RecipeStep.Kind.GT_MACHINE, map, 1, -1, 16,
                List.of(IngredientSpec.consumed(log, 1), IngredientSpec.consumed(ItemKey.fluid("water"), 4)),
                List.of(), false, plank, 6, List.of());
        RecipeStep oil = new RecipeStep("oil", RecipeStep.Kind.GT_MACHINE, map, 1, -1, 8,
                List.of(IngredientSpec.consumed(log, 1), IngredientSpec.consumed(lubricant, 1)),
                List.of(), false, plank, 6, List.of());
        List<PinnedRecipeSpec.SlotInput> slots = List.of(PinnedRecipeSpec.SlotInput.single(log, 1),
                PinnedRecipeSpec.SlotInput.single(lubricant, 1));
        assertSame(oil, PinnedRecipeSpec.findBestMatchingStep(List.of(wet, oil), map, -1, slots));
        assertNull(PinnedRecipeSpec.findBestMatchingStep(List.of(wet), map, -1, slots));
    }
}
