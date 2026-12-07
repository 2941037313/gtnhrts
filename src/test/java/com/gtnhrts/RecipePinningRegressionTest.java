package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.recipe.IRecipeSource;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.PinnedRecipeSpec;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionPlanner;
import com.gtnhrts.recipe.ProductionQueue;
import com.gtnhrts.recipe.RecipeStep;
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

import static org.junit.jupiter.api.Assertions.*;

/**
 * Comprehensive headless regression suite covering all recipe pinning ({@code [R]} / {@code [S]}) workflows:
 * same-machine recipe card disambiguation, strict no-silent-fallback enforcement, diagnostic recipe tree
 * live replanning, GT tool/crowbar pin override, OreDict alternative pinning, and Tinkers/fluid key parity.
 */
public class RecipePinningRegressionTest {

    private static final class MapRecipeSource implements IRecipeSource {
        private final Map<String, List<RecipeStep>> byReg = new HashMap<>();

        void add(RecipeStep step) {
            byReg.computeIfAbsent(step.primaryOutput.registryId, k -> new ArrayList<>()).add(step);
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
}
