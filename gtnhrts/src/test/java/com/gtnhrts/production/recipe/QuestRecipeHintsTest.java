package com.gtnhrts.production.recipe;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class QuestRecipeHintsTest {
    private final ItemKey diode = ItemKey.of("gregtech:gt.metaitem.01", 32715, "二极管");
    private final ItemKey wire = ItemKey.of("gregtech:gt.metaitem.02", 19035, "细铜线");
    private final ItemKey powder = ItemKey.of("gregtech:gt.metaitem.01", 1980, "砷化镓粉");
    private final ItemKey other = ItemKey.of("test:other");
    private final RecipeStep normal = recipe("normal", 1, wire, powder);
    private final RecipeStep alternate = recipe("alternate", 1, wire, other);
    private final Map<ItemKey, Integer> stock = Map.of(wire, 4, powder, 4, other, 4);

    @AfterEach void reset() { QuestRecipeHints.reset(); }

    private RecipeStep recipe(String id, int ticks, ItemKey... parts) {
        List<IngredientSpec> inputs = new ArrayList<>();
        for (ItemKey item : parts) inputs.add(IngredientSpec.consumed(item, 1));
        return new RecipeStep(id, RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, ticks,
                inputs, List.of(), false, diode, 1, List.of());
    }

    private void publish() {
        QuestRecipeHints.Builder builder = new QuestRecipeHints.Builder();
        builder.add(diode, List.of(wire, powder));
        builder.publish();
    }

    private ProductionPlan plan(Map<ItemKey, Integer> inventory, Map<String, String> pins, RecipeStep... options) {
        IRecipeSource source = item -> diode.equals(item) ? Arrays.asList(options) : List.of();
        return ProductionPlanner.plan(diode, 1, true, inventory, List.of(), source, pins);
    }

    @Test void sameCostUsesQuestButNeverOverridesPinsOrMissingStock() {
        publish();
        assertSame(normal, plan(stock, Map.of(), alternate, normal).rootTree.recipe);
        assertSame(alternate, plan(stock, Map.of(diode.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(alternate)),
                alternate, normal).rootTree.recipe);
        assertSame(alternate, plan(Map.of(wire, 1, other, 1), Map.of(), normal, alternate).rootTree.recipe);
        ProductionPlan missing = plan(Map.of(wire, 1), Map.of(), alternate, normal);
        assertFalse(missing.success);
        assertTrue(missing.missing.stream().anyMatch(m -> powder.equals(m.item)));
    }

    @Test void materialAndTimeStillWin() {
        publish();
        RecipeStep cheaper = recipe("cheap", 10, other);
        assertSame(cheaper, plan(stock, Map.of(), normal, cheaper).rootTree.recipe);
        RecipeStep slower = recipe("slow", 100, wire, powder);
        assertSame(alternate, plan(stock, Map.of(), slower, alternate).rootTree.recipe);
    }

    @Test void differentTasksAndDuplicateInputsCannotManufactureAMatch() {
        publish();
        QuestRecipeHints snapshot = QuestRecipeHints.current();
        assertEquals(2, snapshot.score(normal));
        assertEquals(0, snapshot.score(alternate));
        assertEquals(0, snapshot.score(recipe("duplicate", 1, wire, wire)));
        publish();
        assertSame(snapshot, QuestRecipeHints.current());
        QuestRecipeHints.Builder b = new QuestRecipeHints.Builder();
        b.add(diode, List.of(wire, other));
        b.add(diode, List.of(powder, other));
        b.publish();
        assertEquals(0, QuestRecipeHints.current().score(normal));
        assertEquals(2, snapshot.score(normal));
        QuestRecipeHints.reset();
        assertEquals(0, QuestRecipeHints.current().score(alternate));
    }
}
