package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CircuitIngredientTest {
    private final ItemKey generic = ItemKey.of("dreamcraft:CircuitHV", 0);
    private final ItemKey processor = new ItemKey("gregtech:gt.metaitem.01", 32703, "处理器集群", Set.of("circuitAdvanced"));
    private final ItemKey nano = new ItemKey("test:nano", 0, "Nano", Set.of("circuitAdvanced"));
    private final ItemKey hammer = ItemKey.of("test:hammer");
    private final String press = "gt.recipe.formingpress";
    private final WorldStation station = WorldStation.gtMachine(new BlockPos3(1, 1, 1), press, "Press", 3, 0, -1);
    private final RecipeStep conversion = new RecipeStep("press", RecipeStep.Kind.GT_MACHINE, press, 1, 24, 20,
            List.of(IngredientSpec.consumed(processor, 1)), List.of(), false, generic, 1, List.of());

    private RecipeStep craft(IngredientSpec input) {
        return new RecipeStep("hammer", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(input), List.of(), false, hammer, 1, List.of());
    }

    @Test void onlyCoreModTierItemsAreGeneric() {
        for (String tier : "ULV LV MV HV EV IV LuV ZPM UV UHV UEV UIV UMV UXV MAX".split(" "))
            assertTrue(CircuitIngredient.generic(ItemKey.of("dreamcraft:Circuit" + tier, 0)));
        assertFalse(CircuitIngredient.generic(processor));
        assertFalse(CircuitIngredient.generic(ItemKey.of("dreamcraft:CircuitHV", 1)));
        assertFalse(CircuitIngredient.generic(ItemKey.of("other:CircuitHV", 0)));
        assertFalse(IngredientSpec.consumed(generic, 2).accepts(new ItemKey("test:lv", 0, "LV", Set.of("circuitBasic"))));
        assertFalse(IngredientSpec.consumed(processor, 2).accepts(nano));
    }

    @ParameterizedTest @ValueSource(strings = {"single", "indexed", "locked", "allowed"})
    void useExistingProcessorsWithoutPressing(String mode) {
        var input = mode.equals("single") ? IngredientSpec.consumed(generic, 2)
                : IngredientSpec.consumedAny(List.of(generic, nano), 2, "HV");
        var step = craft(input);
        String pin = PinnedRecipeSpec.encodePatternChoice(step, Map.of(0, generic), mode.equals("allowed"), null);
        assertNotNull(pin);
        Map<String, String> pins = mode.equals("indexed") ? Map.of() : Map.of(hammer.canonicalKey(), pin);
        IRecipeSource source = item -> item.equals(hammer) ? List.of(step)
                : item.equals(generic) ? List.of(conversion) : List.of();
        var plan = ProductionPlanner.plan(hammer, 1, true, Map.of(processor, 26), List.of(station), source, pins);
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.stages.size());
        assertEquals(Map.of(processor, 2), plan.stages.get(0).consumedInputs);
        assertEquals(processor, plan.rootTree.children.get(0).item);
        assertEquals(2, plan.rootTree.children.get(0).fromStockCount);
        assertTrue(plan.stages.get(0).recipe.inputs.get(0).accepts(processor));
    }

    @Test void shortagePreviewDebitsTheProcessorEvenWhenAnotherSlotIsMissing() {
        var other = ItemKey.of("test:missing");
        var step = new RecipeStep("device", RecipeStep.Kind.CRAFTING_2X2, "workbench", 0, -1, 1,
                List.of(IngredientSpec.consumed(generic, 2), IngredientSpec.consumed(other, 1)),
                List.of(), false, hammer, 1, List.of());
        var plan = ProductionPlanner.plan(hammer, 1, Map.of(processor, 26), List.of(),
                item -> item.equals(hammer) ? List.of(step) : List.of());
        assertFalse(plan.success);
        assertEquals(List.of(other), plan.missing.stream().map(gap -> gap.item).toList());
        assertTrue(plan.rootTree.children.stream().anyMatch(n -> processor.equals(n.item) && n.fromStockCount == 2));
        assertFalse(new PlanStock(List.of(plan), null).same(Map.of(), Map.of(nano, 2)));
    }

    @Test void missingCircuitsPreferPhysicalBoardAndOrdersStillProduceGenericItem() {
        var input = IngredientSpec.consumedAny(List.of(generic, nano, processor), 2, "HV");
        assertEquals(nano, input.displayAlternative());
        IRecipeSource source = item -> item.equals(hammer) ? List.of(craft(input))
                : item.equals(generic) ? List.of(conversion) : List.of();
        var missing = ProductionPlanner.plan(hammer, 1, Map.of(), List.of(station), source);
        assertNotEquals(generic, missing.rootTree.children.get(0).item);
        var order = ProductionPlanner.plan(generic, 2, Map.of(processor, 26), List.of(station), source);
        assertTrue(order.success, order.summary);
        assertEquals(24, order.stages.get(0).recipe.requiredCircuit);
        assertEquals(generic, order.stages.get(0).recipe.primaryOutput);
    }
}
