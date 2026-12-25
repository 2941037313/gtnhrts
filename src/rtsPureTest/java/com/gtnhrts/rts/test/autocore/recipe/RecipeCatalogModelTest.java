package com.gtnhrts.rts.test.autocore.recipe;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.recipe.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;

public final class RecipeCatalogModelTest {
    public static final class Fixtures {
        public static RecipeId rid(String value) { return RecipeId.parse(value); }
        public static ItemKey item(String name) { return ItemKey.of(name, 0, ""); }
        public static FluidKey fluid(String name) { return FluidKey.of(name, ""); }
        public static Ingredient consume(ItemKey... items) {
            return new Ingredient(List.of(items), List.of(), 1, IngredientUse.CONSUME, 0, 0, 0);
        }
        public static OutputSpec primary(ItemKey item) {
            return new OutputSpec(item, null, 1, 10_000, OutputRole.PRIMARY);
        }
        public static RecipeConditions conditions() {
            return new RecipeConditions(0, 0, false, -1, List.of(ItemKey.of("test:controller", 0, "")),
                    Set.of("test:machine"), false, false);
        }
        public static FuelSpec fuel() {
            return new FuelSpec(List.of(ItemKey.of("test:coal", 0, "")), List.of(), 1, 200, false);
        }
        public static Recipe recipe(String id) {
            return new Recipe(rid(id), "source", RecipeKind.CRAFTING, "test_group",
                    List.of(consume(ItemKey.of("test:input", 0, ""))),
                    List.of(primary(ItemKey.of("test:output", 0, ""))),
                    conditions(), fuel(), 100, Set.of(RecipeFlag.RECYCLE));
        }
        public static Recipe variant(String id, String sourceId, int duration) {
            return new Recipe(rid(id), sourceId, RecipeKind.MACHINE, "test_group",
                    List.of(consume(ItemKey.of("test:input", 0, ""))),
                    List.of(primary(ItemKey.of("test:output", 0, ""))),
                    conditions(), null, duration, Set.of(RecipeFlag.RECYCLE));
        }
    }

    @Test
    void validRecipeIsNormalizedDeterministicallyWithStableContentKey() {
        ItemKey a = ItemKey.of("test:a", 0, "{}");
        ItemKey b = ItemKey.of("test:b", 1, "");
        FluidKey water = FluidKey.of("minecraft:water", "");
        FluidKey lava = FluidKey.of("minecraft:lava", "");
        Ingredient consume = new Ingredient(List.of(b, a, b), List.of(water, lava, water), 10,
                IngredientUse.CONSUME, 500, 5, 0);
        Ingredient tool = new Ingredient(List.of(a), List.of(), 1, IngredientUse.TOOL, 0, 0, 12);
        Ingredient catalyst = new Ingredient(List.of(b), List.of(), 0, IngredientUse.CATALYST, 0, 0, 0);
        Ingredient circuit = new Ingredient(List.of(b), List.of(), 0, IngredientUse.CIRCUIT, 0, 0, 0);
        OutputSpec primary = new OutputSpec(a, null, 1, 10_000, OutputRole.PRIMARY);
        OutputSpec extra = new OutputSpec(null, water, 250, 5_000, OutputRole.EXTRA);
        RecipeConditions conditions = new RecipeConditions(2, 300, true, 3,
                List.of(ItemKey.of("test:z", 0, ""), ItemKey.of("test:y", 0, ""), ItemKey.of("test:z", 0, "")),
                new LinkedHashSet<>(List.of("test:z", "test:a", "test:z")), true, true);
        FuelSpec fuel = new FuelSpec(List.of(ItemKey.of("test:z", 0, ""), ItemKey.of("test:a", 0, "")),
                List.of(lava, water, water), 2, 100, true);
        Recipe raw = new Recipe(Fixtures.rid("test:rich"), "jei", RecipeKind.MACHINE, "gt_machine",
                List.of(consume, tool, catalyst, circuit), List.of(primary, extra), conditions, fuel,
                200, new LinkedHashSet<>(List.of(RecipeFlag.PASSIVE_LINE, RecipeFlag.RECYCLE)));
        RecipeModelResult result = RecipeModelNormalizer.normalize(raw, RecipeModelLimits.standard());
        assertTrue(result.accepted());
        Recipe normalized = result.recipe();
        assertEquals(raw.id(), normalized.id());
        assertEquals(raw.sourceId(), normalized.sourceId());
        assertEquals(List.of(consume, tool, catalyst, circuit).size(), normalized.inputs().size());
        assertEquals(List.of(a, b), normalized.inputs().get(0).anyOfItems());
        assertEquals(List.of(lava, water), normalized.inputs().get(0).anyOfFluids());
        assertEquals(10, normalized.inputs().get(0).count());
        assertEquals(500, normalized.inputs().get(0).consumeChanceBp());
        assertEquals(List.of(primary, extra), normalized.outputs());
        assertEquals(List.of(ItemKey.of("test:y", 0, ""), ItemKey.of("test:z", 0, "")),
                normalized.conditions().controllerAnyOf());
        assertEquals(new LinkedHashSet<>(List.of("test:a", "test:z")),
                normalized.conditions().allowedMachineIds());
        assertEquals(List.of(a, b), normalized.inputs().get(0).anyOfItems());
        assertEquals(List.of(ItemKey.of("test:a", 0, ""), ItemKey.of("test:z", 0, "")),
                normalized.fuel().anyOfItems());
        assertEquals(List.of(lava, water), normalized.fuel().anyOfFluids());
        assertEquals(List.of("PASSIVE_LINE", "RECYCLE"),
                normalized.flags().stream().map(Enum::name).toList());
        assertEquals("test:rich", RecipeStableKeys.recipeKey(normalized));
        String key = RecipeStableKeys.contentKey(normalized);
        assertTrue(key.matches("[0-9a-f]{64}"));
        assertEquals(key, RecipeStableKeys.contentKey(normalized));
        assertEquals(List.of(b, a, b), raw.inputs().get(0).anyOfItems());
        // Null fuel is accepted and changes the content key.
        Recipe noFuel = new Recipe(raw.id(), raw.sourceId(), raw.kind(), raw.machineGroup(),
                raw.inputs(), raw.outputs(), raw.conditions(), null, raw.durationTicks(), raw.flags());
        RecipeModelResult noFuelResult = RecipeModelNormalizer.normalize(noFuel, RecipeModelLimits.standard());
        assertTrue(noFuelResult.accepted());
        assertNull(noFuelResult.recipe().fuel());
        assertNotEquals(key, RecipeStableKeys.contentKey(noFuelResult.recipe()));
    }

    @Test
    void nullRecipeAndLimitViolationsRejectWithoutPartialNormalization() {
        RecipeModelLimits standard = RecipeModelLimits.standard();
        RecipeModelResult nullResult = RecipeModelNormalizer.normalize(null, standard);
        assertFalse(nullResult.accepted());
        assertNull(nullResult.recipe());
        assertEquals("RTS-PLAN-002", nullResult.diagnostics().get(0).code());
        assertEquals("rts.automation.recipe.model.diag.recipe_null", nullResult.diagnostics().get(0).messageKey());
        assertEquals(-1, nullResult.diagnostics().get(0).stageIndex());
        Recipe valid = Fixtures.recipe("test:limit");
        RecipeModelLimits oneInput = new RecipeModelLimits(100, 1, 16, 64, 64, 128);
        Recipe twoInputs = new Recipe(valid.id(), valid.sourceId(), valid.kind(), valid.machineGroup(),
                List.of(valid.inputs().get(0), valid.inputs().get(0)), valid.outputs(), valid.conditions(),
                valid.fuel(), valid.durationTicks(), valid.flags());
        RecipeModelResult tooManyInputs = RecipeModelNormalizer.normalize(twoInputs, oneInput);
        assertFalse(tooManyInputs.accepted());
        assertEquals("RTS-PLAN-002", tooManyInputs.diagnostics().get(0).code());
        assertEquals("rts.automation.recipe.model.diag.inputs_limit", tooManyInputs.diagnostics().get(0).messageKey());
        assertEquals(1, tooManyInputs.diagnostics().get(0).args().get("max"));
        Recipe emptyInputs = new Recipe(valid.id(), valid.sourceId(), valid.kind(), valid.machineGroup(),
                List.of(), valid.outputs(), valid.conditions(), valid.fuel(), valid.durationTicks(), valid.flags());
        RecipeModelResult noInputs = RecipeModelNormalizer.normalize(emptyInputs, standard);
        assertFalse(noInputs.accepted());
        assertEquals("rts.automation.recipe.model.diag.inputs_invalid", noInputs.diagnostics().get(0).messageKey());
        Recipe emptyOutputs = new Recipe(valid.id(), valid.sourceId(), valid.kind(), valid.machineGroup(),
                valid.inputs(), List.of(), valid.conditions(), valid.fuel(), valid.durationTicks(), valid.flags());
        assertFalse(RecipeModelNormalizer.normalize(emptyOutputs, standard).accepted());
        Recipe longSource = new Recipe(valid.id(), "x".repeat(129), valid.kind(), valid.machineGroup(),
                valid.inputs(), valid.outputs(), valid.conditions(), valid.fuel(), valid.durationTicks(), valid.flags());
        assertFalse(RecipeModelNormalizer.normalize(longSource, standard).accepted());
    }

    @Test
    void toolAndCatalystRulesAreRevalidatedBeyondApiConstructors() {
        Recipe base = Fixtures.recipe("test:tool");
        Ingredient badTool = new Ingredient(List.of(ItemKey.of("test:tool", 0, "")), List.of(), 0,
                IngredientUse.TOOL, 0, 0, 0);
        Recipe toolRecipe = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                List.of(badTool), base.outputs(), base.conditions(), base.fuel(), base.durationTicks(), base.flags());
        RecipeModelResult rejectedTool = RecipeModelNormalizer.normalize(toolRecipe, RecipeModelLimits.standard());
        assertFalse(rejectedTool.accepted());
        assertEquals("rts.automation.recipe.model.diag.ingredient_tool", rejectedTool.diagnostics().get(0).messageKey());
        Ingredient badCatalyst = new Ingredient(List.of(ItemKey.of("test:cat", 0, "")), List.of(), 0,
                IngredientUse.CATALYST, 0, 0, 3);
        Recipe catalystRecipe = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                List.of(badCatalyst), base.outputs(), base.conditions(), base.fuel(), base.durationTicks(), base.flags());
        RecipeModelResult rejectedCatalyst = RecipeModelNormalizer.normalize(catalystRecipe, RecipeModelLimits.standard());
        assertFalse(rejectedCatalyst.accepted());
        assertEquals("rts.automation.recipe.model.diag.ingredient_tool", rejectedCatalyst.diagnostics().get(0).messageKey());
        // P005 constructors already reject these invalid shapes before normalization.
        assertThrows(IllegalArgumentException.class, () -> new OutputSpec(ItemKey.of("test:a", 0, ""),
                FluidKey.of("test:f", ""), 1, 100, OutputRole.PRIMARY));
        assertThrows(IllegalArgumentException.class, () -> new OutputSpec(ItemKey.of("test:a", 0, ""), null,
                0, 100, OutputRole.PRIMARY));
        assertThrows(IllegalArgumentException.class, () -> new OutputSpec(ItemKey.of("test:a", 0, ""), null,
                1, 10_001, OutputRole.PRIMARY));
        assertThrows(IllegalArgumentException.class, () -> new Recipe(base.id(), base.sourceId(), base.kind(),
                base.machineGroup(), base.inputs(), List.of(Fixtures.primary(ItemKey.of("test:a", 0, "")),
                        Fixtures.primary(ItemKey.of("test:b", 0, ""))), base.conditions(), base.fuel(),
                base.durationTicks(), base.flags()));
        assertThrows(IllegalArgumentException.class, () -> new Ingredient(List.of(ItemKey.of("test:a", 0, "")),
                List.of(), 0, IngredientUse.CONSUME, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Ingredient(List.of(ItemKey.of("test:a", 0, "")),
                List.of(), 1, IngredientUse.CIRCUIT, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Ingredient(List.of(ItemKey.of("test:a", 0, "")),
                List.of(), 1, IngredientUse.TOOL, 5, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Ingredient(List.of(ItemKey.of("test:a", 0, "")),
                List.of(), 7, IngredientUse.CONSUME, 0, 5, 0));
        assertThrows(IllegalArgumentException.class, () -> new FuelSpec(List.of(), List.of(), 1, 200, false));
        assertThrows(IllegalArgumentException.class, () -> new FuelSpec(List.of(ItemKey.of("test:a", 0, "")),
                List.of(), 0, 200, false));
        assertEquals("RTS-PLAN-010", RecipeModelDiagnostics.quantum("ingredient_quantum", "test:q", Map.of()).code());
        assertEquals("rts.automation.recipe.model.diag.ingredient_quantum",
                RecipeModelDiagnostics.quantum("ingredient_quantum", "test:q", Map.of()).messageKey());
    }
}
