package com.gtnhrts.production.recipe;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SingleUseToolsTest {
    static final ItemKey SAW = ItemKey.of("gregtech:gt.metatool.01", 10, "Saw");
    static final ItemKey ONCE = ItemKey.of("gregtech:gt.ggfab.d1", 7, "一次性锯");
    static final ItemKey LOG = ItemKey.of("minecraft:log", 0);
    static final ItemKey OUT = ItemKey.of("minecraft:planks", 0);

    static RecipeStep craft(List<ItemKey> tools) {
        var slot = IngredientSpec.tool(tools, "saw");
        var log = IngredientSpec.consumed(LOG, 1);
        return new RecipeStep("craft:340:wood", RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table", 0, -1, 1, List.of(log, slot), List.of(slot, log),
                true, OUT, 1, List.of());
    }

    static IRecipeSource recipes(RecipeStep raw) {
        return item -> item.equals(OUT) ? List.of(raw) : List.of();
    }

    static ProductionPlan order(IRecipeSource recipes, Map<ItemKey, Integer> stock, String pin) {
        return ProductionPlanner.plan(OUT, 4, true, stock, List.of(), recipes,
                pin == null ? Map.of() : Map.of(OUT.canonicalKey(), pin), null, null);
    }

    @Test void registrySeparatesAllEightDisposableToolsFromTheirMoldsInAnyLanguage() {
        for (int i = 0; i < 8; i++) {
            assertTrue(SingleUseTools.isSingleUse(ItemKey.of("gregtech:gt.ggfab.d1", i, "unknown")));
            assertFalse(SingleUseTools.isSingleUse(ItemKey.of("gregtech:gt.ggfab.d1", i + 30, "Single Use Saw")));
        }
        assertFalse(SingleUseTools.isSingleUse(ItemKey.of("gregtech:gt.ggfab.d1", ItemKey.WILDCARD_META)));
        assertFalse(SingleUseTools.isSingleUse(ItemKey.of("test:mold_single_use_file")));
        assertFalse(SingleUseTools.isSingleUse(ItemKey.of("test:chip", 0, "一次性锯")));
        assertFalse(SingleUseTools.isSingleUse(ItemKey.of("test:single_use_battery")));
        assertTrue(SingleUseTools.isSingleUse(ItemKey.of("test:single_use_saw")));
        assertTrue(SingleUseTools.isSingleUse(new ItemKey("other:tool", 1, "一次性扳手", Set.of("craftingToolWrench"))));
    }

    @Test void mixedDictionaryIsSplitInTheInputAndGridWithoutChangingTheSource() {
        var raw = craft(List.of(ONCE, SAW));
        var options = recipes(raw).enabledProductionRecipes(OUT);
        assertEquals(2, options.size());
        assertEquals(options, RecipeDirection.productionRecipes(options));
        var durable = options.get(0);
        var disposable = options.get(1);
        assertFalse(durable.usesDisposableTool());
        assertTrue(disposable.usesDisposableTool());
        assertTrue(durable.craftingGrid.get(0).nonConsumed);
        assertEquals(List.of(SAW), durable.craftingGrid.get(0).alternatives);
        assertFalse(disposable.craftingGrid.get(0).nonConsumed);
        assertEquals(List.of(ONCE), disposable.craftingGrid.get(0).alternatives);
        assertSame(disposable.inputs.get(1), disposable.craftingGrid.get(0));
        assertEquals(2, raw.inputs.get(1).alternatives.size());
        assertTrue(raw.inputs.get(1).nonConsumed);
        assertNotEquals(durable.successfulRouteSignature(), disposable.successfulRouteSignature());
    }

    @Test void fourBatchesCannotSpendASingleDisposableSawFourTimes() {
        var source = recipes(craft(List.of(ONCE)));
        var blocked = order(source, Map.of(LOG, 4, ONCE, 1), null);
        assertFalse(blocked.success);
        assertEquals(1, blocked.missing.size(), blocked.summary);
        assertEquals(ONCE, blocked.missing.get(0).item);
        assertEquals(3, blocked.missing.get(0).missingCount);
        var supplied = order(source, Map.of(LOG, 4, ONCE, 4), null);
        assertTrue(supplied.success, supplied.summary);
        assertEquals(4, supplied.baseResourcesUsed.get(ONCE));
        assertTrue(supplied.stages.get(0).requiredTools.isEmpty());
    }

    @Test void defaultsAndPinsAreIndependentEvenForAnOldMixedCard() {
        var raw = craft(List.of(ONCE, SAW));
        var source = recipes(raw);
        var options = source.enabledProductionRecipes(OUT);
        var stock = Map.of(LOG, 4, SAW.withCraftUses(4), 1, ONCE, 4);
        var automatic = order(source, stock, null);
        assertTrue(automatic.success, automatic.summary);
        assertEquals(List.of(SAW), automatic.stages.get(0).requiredTools);
        assertFalse(automatic.baseResourcesUsed.containsKey(ONCE));
        var manuallySelected = order(source, stock, PinnedRecipeSpec.encodeIndexedChoice(options.get(1)));
        assertTrue(manuallySelected.success);
        assertEquals(4, manuallySelected.baseResourcesUsed.get(ONCE));
        assertTrue(order(source, stock, PinnedRecipeSpec.encodeIndexedChoice(raw)).success);
        var oldChoice = PinnedRecipeSpec.encodeWithFocusedInputs(raw,
                List.of(PinnedRecipeSpec.SlotInput.single(ONCE, 1)));
        assertNotNull(oldChoice);
        var oldPlan = order(source, stock, oldChoice);
        assertTrue(oldPlan.success, oldPlan.summary);
        assertEquals(4, oldPlan.baseResourcesUsed.get(ONCE));
        var blocked = DisabledRecipes.EMPTY.disable(raw).applyTo(source);
        assertTrue(blocked.enabledProductionRecipes(OUT).isEmpty());
        var onlyDisposable = DisabledRecipes.EMPTY.disable(options.get(0)).applyTo(source);
        assertEquals(1, onlyDisposable.enabledProductionRecipes(OUT).size());
        assertEquals(4, order(onlyDisposable, stock, null).baseResourcesUsed.get(ONCE));
    }

    @Test void machineOnlyManualCardStillDescribesOneRecipeAfterSplittingItsToolSlot() {
        var raw = craft(List.of(ONCE, SAW));
        var stock = Map.of(LOG, 4, SAW.withCraftUses(4), 1, ONCE, 4);
        var pins = Map.of(ProductionQueue.MANUAL_TREE_KEY, "1", OUT.canonicalKey(), raw.machineId);
        var resolved = ProductionPlanner.plan(OUT, 4, true, stock, List.of(), recipes(raw), pins);
        assertTrue(resolved.success, resolved.summary);
        assertEquals(List.of(SAW), resolved.stages.get(0).requiredTools);
        var other = craft(List.of(ONCE));
        var ambiguous = ProductionPlanner.plan(OUT, 4, true, stock, List.of(),
                key -> key.equals(OUT) ? List.of(raw, other) : List.of(), pins);
        assertFalse(ambiguous.success);
    }

    @Test void twoToolSlotsHaveIndependentChoicesAndConsumption() {
        var saw = IngredientSpec.tool(List.of(SAW, ONCE), "saw");
        var file = IngredientSpec.tool(List.of(ItemKey.of("gregtech:gt.metatool.01", 18),
                ItemKey.of("gregtech:gt.ggfab.d1", 0)), "file");
        var recipe = new RecipeStep("craft:41", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(saw, file), List.of(file, saw), true, OUT, 1, List.of());
        var options = recipes(recipe).enabledProductionRecipes(OUT);
        assertEquals(4, options.size());
        assertEquals(4, options.stream().map(RecipeStep::successfulRouteSignature).distinct().count());
        for (var step : options) {
            assertSame(step.inputs.get(0), step.craftingGrid.get(1));
            assertSame(step.inputs.get(1), step.craftingGrid.get(0));
        }
    }
}
