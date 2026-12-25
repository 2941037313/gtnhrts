package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

/** 同台机器上成品回收必须消失，正向加工仍然可以下单。 */
class RecoveryRecipeFilterTest {
    private static final ItemKey ORE = tagged("rawOreIron");
    private static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot");
    private static final ItemKey DUST = tagged("dustIron");
    private static final ItemKey PLATE = tagged("plateIron");
    private static final ItemKey HULL = ItemKey.of("gregtech:gt.blockmachines", 10);
    private static final ItemKey OXYGEN = ItemKey.fluid("oxygen");

    private static ItemKey tagged(String tag) {
        return new ItemKey("test:" + tag, 0, tag, Set.of(tag));
    }

    private static RecipeStep step(String machine, ItemKey output, boolean marked, IngredientSpec... inputs) {
        return new RecipeStep(machine + ":" + inputs[0].label, RecipeStep.Kind.GT_MACHINE, "gt.recipe." + machine,
                1, -1, 0, false, marked, 20, Arrays.asList(inputs), List.of(), false, output, 1, List.of());
    }

    private static void verifyBothDirections(RecipeStep recycle, RecipeStep forward) {
        List<RecipeStep> original = List.of(recycle, forward);
        assertEquals(List.of(forward), RecipeDirection.productionRecipes(original));
        assertEquals(2, original.size());
    }

    @Test
    void disassemblyOfStockedMachinesIsNotASourceOfPartsEvenWithAnOldPin() {
        ItemKey motor = ItemKey.of("test:lv_motor");
        RecipeStep dismantle = new RecipeStep("gtnr:reverse", RecipeStep.Kind.GT_MACHINE,
                "gtnr.recipe.disassembler", 1, -1, 600, List.of(consumed(HULL, 1)), List.of(), false,
                motor, 2, List.of());
        RecipeStep assemble = step("assembler", HULL, false, consumed(motor, 1));
        // 同一订单的两项需求是兄弟节点。先拆库存整机，再用剩下的电机装回，会绕开递归栈的祖先检查。
        ItemKey product = ItemKey.of("test:product");
        RecipeStep finish = step("assembler", product, false, consumed(motor, 1), consumed(HULL, 1));
        Map<ItemKey, List<RecipeStep>> recipes = Map.of(
                motor, List.of(dismantle), HULL, List.of(assemble), product, List.of(finish));
        IRecipeSource source = key -> recipes.getOrDefault(key, List.of());
        List<WorldStation> machines = List.of(
                WorldStation.gtMachine(new BlockPos3(1, 64, 1), dismantle.machineId, "Disassembler", 1, 300, -1),
                WorldStation.gtMachine(new BlockPos3(2, 64, 1), assemble.machineId, "Assembler", 1, 301, -1));
        Map<ItemKey, Integer> stock = Map.of(HULL, 1);
        Map<String, String> pins = Map.of(motor.canonicalKey(), PinnedRecipeSpec.encode(dismantle));
        ProductionPlan order = ProductionPlanner.plan(product, 1, stock, machines, source);

        assertFalse(order.success, () -> order.stages.stream().map(s -> s.recipe.machineId).toList().toString());
        assertTrue(order.stages.isEmpty());
        assertTrue(order.rootTree.hasUnverifiedBranch);
        assertFalse(ProductionPlanner.plan(motor, 1, stock, machines, source).success);
        assertFalse(ProductionPlanner.plan(motor, 1, true, stock, machines, source, pins).success);
        assertTrue(ProductionPlanner.diagnosticRecipeChoices(motor, source).isEmpty());
        assertTrue(ProductionPlanner.recipeChoiceCandidates(motor, 1, stock, machines, source, null).isEmpty());
        assertFalse(ProductionPlanner.plan(HULL, 1, stock, machines, source).success);
        assertTrue(ProductionPlanner.plan(HULL, 1, Map.of(motor, 1), machines, source).success);

        RecipeStep makeMotor = step("assembler", motor, false, consumed(PLATE, 1));
        IRecipeSource both = key -> motor.equals(key) ? List.of(dismantle, makeMotor) : source.findRecipesProducing(key);
        ProductionPlan shortage = ProductionPlanner.plan(product, 1, stock, machines, both);
        assertEquals(List.of(PLATE), shortage.missing.stream().map(m -> m.item).toList());
        ProductionPlan ready = ProductionPlanner.plan(product, 1, Map.of(HULL, 1, PLATE, 1), machines, both);
        assertTrue(ready.success, ready.summary);
        assertEquals(List.of(makeMotor, finish), ready.stages.stream().map(s -> s.recipe).toList());
    }

    @Test
    void recoveryMapIdsAndNeiOverlaysAreExcludedWithoutARecycleFlag() {
        RecipeStep forward = step("assembler", PLATE, false, consumed(IRON, 1));
        for (String id : List.of("gt.recipe.recycler", "gt.recipe.disassembler", "ic.recipe.recycler",
                "ic2.recycler", "gtnr.recipe.disassembler", "otht.recipe.RCY")) {
            RecipeStep recovery = new RecipeStep("reverse", RecipeStep.Kind.GT_MACHINE, id,
                    1, -1, 20, List.of(consumed(HULL, 1)), List.of(), false, PLATE, 1, List.of());
            assertAll(id,
                    () -> verifyBothDirections(recovery, forward),
                    () -> assertTrue(PinnedRecipeSpec.isUnsupportedNonCraftingHandler("GTNEIDefaultHandler", id, "")),
                    () -> assertTrue(PinnedRecipeSpec.isUnsupportedNonCraftingHandler("GTNEIDefaultHandler", "", id)));
        }
        assertFalse(PinnedRecipeSpec.isUnsupportedNonCraftingHandler("GTNEIDefaultHandler", "", forward.machineId));
    }

    @Test
    void oxygenDoesNotHideAnArcFurnaceRecoveryAndIronCanStillBeRefined() {
        ItemKey wrought = tagged("ingotWroughtIron");
        for (String machine : List.of("arcfurnace", "plasmaarcfurnace")) {
            RecipeStep forward = step(machine, wrought, false, consumed(IRON, 1), consumed(OXYGEN, 32));
            for (boolean flagged : List.of(false, true)) {
                verifyBothDirections(step(machine, wrought, flagged, consumed(HULL, 1), consumed(OXYGEN, 32)), forward);
            }
        }
    }

    @Test
    void crushingOresAndBaseIngotsSurvivesEvenWithAnAmbiguousGtFlag() {
        for (String machine : List.of("macerator", "pulverizer", "hammer")) {
            for (ItemKey feed : List.of(ORE, tagged("crushedIron"), tagged("dustPureIron"), IRON)) {
                verifyBothDirections(step(machine, DUST, false, consumed(PLATE, 1)),
                        step(machine, DUST, true, consumed(feed, 1)));
            }
        }
    }

    @Test
    void recoveryWithNoGtFlagAndNoOreTagIsHiddenFromBothMenusAndExecution() {
        for (ItemKey finished : List.of(ItemKey.of("Forestry:engine", 1), ItemKey.of("bartworks:BioLabModules"),
                ItemKey.of("dreamcraft:Tier3Booster"), ItemKey.of("gregtech:gt.metaitem.02", 32471))) {
            RecipeStep recovery = step("hammer", DUST, false, consumed(finished, 1));
            RecipeStep forward = step("hammer", DUST, false, consumed(ORE, 1));
            IRecipeSource recipes = key -> key.equals(DUST) ? List.of(recovery, forward) : List.of();
            List<WorldStation> machines = List.of(WorldStation.gtMachine(new BlockPos3(1, 64, 1),
                    forward.machineId, "hammer", 1, 300, -1));
            Map<ItemKey, Integer> stock = Map.of(finished, 4);
            assertEquals(List.of(forward), ProductionPlanner.diagnosticRecipeChoices(DUST, recipes));
            assertEquals(List.of(forward), ProductionPlanner.recipeChoiceCandidates(DUST, 1, stock, machines, recipes, null));
            ProductionPlan plan = ProductionPlanner.plan(DUST, 1, stock, machines, recipes);
            assertFalse(plan.success);
            assertEquals(ORE, plan.missing.get(0).item);
            assertSame(forward, ProductionPlanner.plan(DUST, 1, Map.of(ORE, 1), machines, recipes).rootTree.recipe);
        }
    }

    @Test
    void mixedOreDictionarySlotKeepsOnlyTheFeedstockWithoutChangingTheRegistry() {
        IngredientSpec mixed = IngredientSpec.consumedAny(List.of(PLATE, ORE), 2, "mixed");
        RecipeStep recipe = step("macerator", DUST, false, mixed);
        RecipeStep filtered = RecipeDirection.productionRecipes(List.of(recipe)).get(0);
        assertEquals(List.of(ORE), filtered.inputs.get(0).alternatives);
        assertEquals(2, filtered.inputs.get(0).count);
        assertEquals(List.of(PLATE, ORE), recipe.inputs.get(0).alternatives);
        assertSame(filtered, RecipeDirection.productionRecipes(List.of(filtered)).get(0));
    }

    @Test
    void aReusableMoldAndAnUpgradeRecipeAreNotRecycling() {
        ItemKey mold = ItemKey.of("gregtech:gt.metaitem.01", 32306);
        IngredientSpec catalyst = IngredientSpec.nonConsumedCatalyst(mold);
        verifyBothDirections(step("alloysmelter", IRON, false, consumed(PLATE, 1), catalyst),
                step("alloysmelter", IRON, false, consumed(DUST, 1), catalyst));
        verifyBothDirections(step("fluidextractor", ItemKey.fluid("molten.plastic"), false,
                        consumed(ItemKey.of("gregtech:gt.metaitem.01", 32401), 1)),
                step("fluidextractor", ItemKey.fluid("molten.plastic"), false, consumed(tagged("ingotPlastic"), 1)));
        verifyBothDirections(step("assembler", tagged("circuitBasic"), false,
                        consumed(ItemKey.of("gregtech:gt.sensorcard"), 1), IngredientSpec.circuit(1)),
                step("assembler", tagged("circuitGood"), false, consumed(tagged("circuitBasic"), 1), consumed(PLATE, 2)));
    }

    @Test
    void ordinaryIronWinsWhenBothMetalsAreAvailableButWroughtStillWorksAlone() {
        ItemKey wrought = tagged("ingotWroughtIron");
        RecipeStep craft = new RecipeStep("craft:plate", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumedAny(List.of(wrought, IRON), 1, "iron")),
                List.of(), false, PLATE, 1, List.of());
        IRecipeSource source = key -> key.equals(PLATE) ? List.of(craft) : List.of();
        ProductionPlan both = ProductionPlanner.plan(PLATE, 1, Map.of(wrought, 2, IRON, 2), List.of(), source);
        assertTrue(both.success, both.summary);
        assertEquals(Map.of(IRON, 1), both.stages.get(0).consumedInputs);
        ProductionPlan only = ProductionPlanner.plan(PLATE, 1, Map.of(wrought, 1), List.of(), source);
        assertTrue(only.success, only.summary);
        assertEquals(Map.of(wrought, 1), only.stages.get(0).consumedInputs);
    }
}
