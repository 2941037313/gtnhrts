package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeStep.ItemAmount;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class PatternProductTest {
    private static final ItemKey CARBON = ItemKey.of("test:tiny_carbon");
    private static final ItemKey GAS = ItemKey.fluid("severelysteamcracked.gas");
    private static final ItemKey ETHYLENE = ItemKey.fluid("ethylene");
    private static final ItemKey METHANE = ItemKey.fluid("methane");
    private static final String MACHINE = "gt.recipe.distillery";

    private static RecipeStep distill(Object recipe, ItemKey product, int count, int circuit, ItemAmount... extras) {
        return new RecipeStep("gt:" + MACHINE + ":0:" + product.canonicalKey(), RecipeStep.Kind.GT_MACHINE,
                MACHINE, 1, circuit, 0, false, false, 10000, 1, 0, 240,
                List.of(IngredientSpec.circuit(circuit), IngredientSpec.consumed(GAS, 1000)),
                List.of(), false, product, count, List.of(extras)).withProductsOf(recipe);
    }

    @Test void selectingEthyleneReplacesCarbonAndPlansTheCorrectBatches(@TempDir Path dir) {
        var card = new Object();
        var carbon = distill(card, CARBON, 1, 3, new ItemAmount(ETHYLENE, 300));
        var ethylene = distill(card, ETHYLENE, 300, 3, new ItemAmount(CARBON, 1));
        var another = distill(new Object(), ETHYLENE, 200, 3, new ItemAmount(CARBON, 1));
        IRecipeSource index = key -> Stream.of(another, carbon, ethylene)
                .filter(step -> step.primaryOutput.equals(key)).toList();
        var file = dir.resolve("world.json").toFile();
        var queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(file);
        var initial = new PatternInputs(carbon, List.of(carbon), null, index);
        assertTrue(queue.saveEditedPattern(CARBON, initial.pin(), null));
        assertEquals(List.of(carbon, ethylene), initial.products());
        var choices = initial.resolve(List.of());
        assertTrue(choices.editableOutput(), "a co-product can be chosen even when its stock is zero");
        assertSame(ethylene, choices.outputs().get(ETHYLENE));
        assertTrue(initial.changesOutput(ETHYLENE));
        assertFalse(initial.changesOutput(METHANE));
        assertNull(initial.chooseOutput(METHANE));
        var chosen = initial.chooseOutput(ETHYLENE);
        assertSame(ethylene, chosen.step);
        assertEquals(ETHYLENE, chosen.output());
        assertEquals("300 L", PatternEditor.yieldLabel(chosen.step));
        assertEquals(3, chosen.step.requiredCircuit);
        assertEquals(CARBON, chosen.step.extraOutputs.get(0).item);
        assertEquals(1, chosen.step.extraOutputs.get(0).count);
        assertNull(PinnedRecipeSpec.pinnedOutputOverride(chosen.pin()));
        assertTrue(PinnedRecipeSpec.matchesExactRecipe(ethylene, chosen.pin()));
        assertFalse(PinnedRecipeSpec.matchesExactRecipe(another, chosen.pin()));
        assertFalse(PinnedRecipeSpec.matchesExactRecipe(carbon, chosen.pin()));
        assertSame(carbon, chosen.chooseOutput(CARBON).step);
        assertTrue(queue.saveEditedPattern(chosen.step.primaryOutput, chosen.pin(), queue.patternChoices().get(0)));
        var reopened = new ProductionQueue();
        reopened.useSuccessfulRecipeWorld(file);
        reopened.setRequirePatterns(true);
        assertNull(reopened.patternFor(CARBON));
        assertEquals(chosen.pin(), reopened.patternFor(ETHYLENE));
        reopened.addManualTreeEntry(ETHYLENE, null, 600, null);
        var order = reopened.getSelectedEntry();
        var station = WorldStation.gtMachine(new BlockPos3(1, 64, 1), MACHINE, "HV", 3, 1, 3);
        reopened.replanAll(Map.of(GAS, 2000), List.of(station), index);
        var plan = order.getLastPlan();
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.stages.size());
        var stage = plan.stages.get(0);
        assertEquals(ETHYLENE, stage.recipe.primaryOutput);
        assertEquals(2, stage.batches);
        assertEquals(600, stage.expectedOutputCount);
        assertEquals(Map.of(GAS, 2000), stage.consumedInputs);
    }

    @Test void ethyleneBatchesAlsoSupplyTheCarbonForTheNextStep() {
        var card = new Object();
        var carbon = distill(card, CARBON, 1, 3, new ItemAmount(ETHYLENE, 300));
        var ethylene = distill(card, ETHYLENE, 300, 3, new ItemAmount(CARBON, 1));
        var product = ItemKey.of("test:composite");
        var mixer = "gt.recipe.mixer";
        var mix = new RecipeStep("mix", RecipeStep.Kind.GT_MACHINE, mixer, 1, -1, 40,
                List.of(IngredientSpec.consumed(ETHYLENE, 600), IngredientSpec.consumed(CARBON, 2)),
                List.of(), false, product, 1, List.of());
        IRecipeSource index = key -> Stream.of(carbon, ethylene, mix)
                .filter(step -> step.primaryOutput.equals(key)).toList();
        var chosen = new PatternInputs(carbon, List.of(carbon), null, index).chooseOutput(ETHYLENE);
        var machines = List.of(WorldStation.gtMachine(new BlockPos3(1, 64, 1), MACHINE, "HV", 3, 1, 3),
                WorldStation.gtMachine(new BlockPos3(2, 64, 1), mixer, "HV", 3, 1, -1));
        // Only the edited ethylene pattern is available. Both portions of carbon must come from its extras.
        var plan = ProductionPlanner.plan(product, 1, Map.of(GAS, 2000), machines,
                key -> key.equals(CARBON) ? List.of() : index.findRecipesProducing(key));
        assertTrue(plan.success, plan.summary);
        assertEquals(2, plan.stages.size());
        var runs = plan.stages.stream().filter(s -> s.recipe.primaryOutput.equals(ETHYLENE)).findFirst().orElseThrow();
        assertTrue(PinnedRecipeSpec.matchesExactRecipe(runs.recipe, chosen.pin()));
        assertEquals(2, runs.batches);
        assertEquals(Map.of(GAS, 2000), runs.consumedInputs);
    }

    @Test void repeatedProductUsesTheGuaranteedSlotWithoutAddingRandomBonuses() {
        var card = new Object();
        var ethylene = distill(card, ETHYLENE, 300, 3, new ItemAmount(CARBON, 1));
        var carbon = distill(card, CARBON, 1, 3, new ItemAmount(ETHYLENE, 300));
        var bonus = new RecipeStep("bonus", RecipeStep.Kind.GT_MACHINE, MACHINE, 1, 3, 0,
                false, false, 8000, 1, 1, 240, carbon.inputs, List.of(), false, CARBON, 5,
                List.of(new ItemAmount(ETHYLENE, 300))).withProductsOf(card);
        var fromFluid = new PatternInputs(ethylene, List.of(ethylene), null, key -> List.of(bonus, carbon));
        assertEquals(List.of(ethylene, carbon), fromFluid.products());
        assertSame(carbon, fromFluid.chooseOutput(CARBON).step);
        var randomOnly = new PatternInputs(ethylene, List.of(ethylene), null, key -> List.of(bonus));
        assertSame(bonus, randomOnly.chooseOutput(CARBON).step);
    }

    @Test void missingOrUnrelatedProductsAndFixedTreeNodesCannotChangeTheDemand() {
        var first = new Object();
        var carbon = distill(first, CARBON, 1, 3, new ItemAmount(ETHYLENE, 300));
        var other = distill(new Object(), ETHYLENE, 300, 3, new ItemAmount(CARBON, 1));
        var unrelated = new PatternInputs(carbon, List.of(carbon), null, key -> List.of(other));
        assertEquals(List.of(carbon), unrelated.products());
        assertFalse(unrelated.resolve(List.of(ETHYLENE)).editableOutput());
        assertNull(unrelated.chooseOutput(ETHYLENE));
        var tree = new PatternInputs(carbon, List.of(carbon), null);
        assertEquals(List.of(carbon), tree.products());
        assertNull(tree.chooseOutput(ETHYLENE));
        assertFalse(PinnedRecipeSpec.canSpecifyOutput(CARBON, ETHYLENE));
    }

    @Test void changingOutputsKeepsThePinnedInputStockPolicyAndRealSlot() {
        var card = new Object();
        var feed = IngredientSpec.consumedAny(List.of(GAS, METHANE), 1000, "feed");
        var slag = ItemKey.of("test:slag");
        var amounts = List.of(new ItemAmount(CARBON, 1), new ItemAmount(slag, 3),
                new ItemAmount(ETHYLENE, 300), new ItemAmount(METHANE, 700));
        var methods = amounts.stream().map(a -> new RecipeStep("gt:tower:4:" + a.item.canonicalKey(),
                RecipeStep.Kind.GT_MACHINE, "gt.recipe.distillationtower", 2, -1, 0, false, false, 10000, 2,
                a.item.equals(slag) ? 1 : 0, 120, List.of(feed), List.of(), false, a.item, a.count,
                amounts.stream().filter(other -> a != other).toList()).withProductsOf(card)).toList();
        IRecipeSource index = key -> methods.stream().filter(step -> key.equals(step.primaryOutput)).toList();
        var first = methods.get(0);
        var draft = new PatternInputs(first, List.of(first), null, index);
        var selected = draft.chooseItemDirect(0, METHANE, draft.recipes).toggleOres();
        String pin = PinnedRecipeSpec.withStockOnlyInputs(selected.pin(), java.util.Set.of(METHANE.canonicalKey()));
        var opened = new PatternInputs(first, List.of(first), pin, index);
        assertEquals(methods, opened.products());
        var chosen = opened.chooseOutput(ETHYLENE).chooseOutput(METHANE).chooseOutput(slag);
        assertEquals(1, chosen.step.primaryOutputSlotIndex);
        assertEquals(2, chosen.step.actualFluidOutputSlots);
        assertEquals(3, chosen.step.primaryOutputCount);
        assertEquals(3, chosen.step.extraOutputs.size());
        assertEquals(METHANE, chosen.get(0));
        assertTrue(chosen.allowOres);
        assertEquals(java.util.Set.of(METHANE.canonicalKey()), PinnedRecipeSpec.stockOnlyInputs(chosen.pin()));
        var locked = PinnedRecipeSpec.narrowStepToPinnedInputs(chosen.step, chosen.pin());
        assertEquals(List.of(METHANE), locked.inputs.get(0).alternatives);
    }
}
