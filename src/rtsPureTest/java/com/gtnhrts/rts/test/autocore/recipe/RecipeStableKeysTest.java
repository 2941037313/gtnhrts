package com.gtnhrts.rts.test.autocore.recipe;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.recipe.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class RecipeStableKeysTest {
    @Test
    void anyOfOrderAndDuplicatesNormalizeToSameContentKeyWithoutCrossKindMerge() {
        ItemKey a = ItemKey.of("test:a", 0, "");
        ItemKey b = ItemKey.of("test:b", 0, "");
        FluidKey water = FluidKey.of("minecraft:water", "");
        FluidKey lava = FluidKey.of("minecraft:lava", "");
        Ingredient i1 = new Ingredient(List.of(b, a, b), List.of(water, lava, water), 1,
                IngredientUse.CONSUME, 0, 0, 0);
        Ingredient i2 = new Ingredient(List.of(a, b), List.of(lava, water), 1,
                IngredientUse.CONSUME, 0, 0, 0);
        RecipeConditions c1 = new RecipeConditions(0, 0, false, -1, List.of(),
                new LinkedHashSet<>(List.of("m:b", "m:a", "m:b")), false, false);
        RecipeConditions c2 = new RecipeConditions(0, 0, false, -1, List.of(),
                new LinkedHashSet<>(List.of("m:a", "m:b")), false, false);
        Recipe base = RecipeCatalogModelTest.Fixtures.recipe("test:normalize-key");
        Recipe r1 = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(), List.of(i1),
                base.outputs(), c1, base.fuel(), base.durationTicks(), base.flags());
        Recipe r2 = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(), List.of(i2),
                base.outputs(), c2, base.fuel(), base.durationTicks(), base.flags());
        Recipe n1 = RecipeModelNormalizer.normalize(r1, RecipeModelLimits.standard()).recipe();
        Recipe n2 = RecipeModelNormalizer.normalize(r2, RecipeModelLimits.standard()).recipe();
        assertEquals(n1, n2);
        assertEquals(RecipeStableKeys.contentKey(n1), RecipeStableKeys.contentKey(n2));
        assertEquals(2, n1.inputs().get(0).anyOfItems().size());
        assertEquals(2, n1.inputs().get(0).anyOfFluids().size());
        assertEquals("f:14:minecraft:lava:0:", n1.inputs().get(0).anyOfFluids().get(0).canonical());
        assertEquals("i:6:test:a:0:0:", n1.inputs().get(0).anyOfItems().get(0).canonical());
        assertEquals("f:15:minecraft:water:0:", n1.inputs().get(0).anyOfFluids().get(1).canonical());
        assertTrue(RecipeStableKeys.contentKey(n1).matches("[0-9a-f]{64}"));
        assertEquals("test:normalize-key#in/0", RecipeStableKeys.ingredientKey(base.id(), 0));
        assertEquals("test:normalize-key#out/1", RecipeStableKeys.outputKey(base.id(), 1));
        assertThrows(IllegalArgumentException.class, () -> RecipeStableKeys.ingredientKey(base.id(), -1));
        assertThrows(IllegalArgumentException.class, () -> RecipeStableKeys.outputKey(base.id(), -1));
        assertThrows(IllegalArgumentException.class, () -> RecipeContentEncoder.encode(null));
    }

    @Test
    void changingInputOutputOrderDurationFlagsOrFuelChangesContentKey() {
        ItemKey a = ItemKey.of("test:a", 0, "");
        ItemKey b = ItemKey.of("test:b", 0, "");
        Ingredient i1 = new Ingredient(List.of(a), List.of(), 1, IngredientUse.CONSUME, 0, 0, 0);
        Ingredient i2 = new Ingredient(List.of(b), List.of(), 1, IngredientUse.CONSUME, 0, 0, 0);
        OutputSpec o1 = new OutputSpec(a, null, 1, 10_000, OutputRole.PRIMARY);
        OutputSpec o2 = new OutputSpec(b, null, 1, 10_000, OutputRole.EXTRA);
        Recipe base = new Recipe(RecipeId.parse("test:order"), "source", RecipeKind.MACHINE, "group",
                List.of(i1, i2), List.of(o1, o2), new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false),
                null, 100, Set.of(RecipeFlag.RECYCLE));
        Recipe reorderedInputs = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                List.of(i2, i1), base.outputs(), base.conditions(), base.fuel(), base.durationTicks(), base.flags());
        Recipe reorderedOutputs = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                base.inputs(), List.of(o2, o1), base.conditions(), base.fuel(), base.durationTicks(), base.flags());
        Recipe longer = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                base.inputs(), base.outputs(), base.conditions(), base.fuel(), 101, base.flags());
        Recipe noFlag = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                base.inputs(), base.outputs(), base.conditions(), base.fuel(), base.durationTicks(), Set.of());
        Recipe fuel = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                base.inputs(), base.outputs(), base.conditions(),
                new FuelSpec(List.of(a), List.of(), 1, 200, false), base.durationTicks(), base.flags());
        String baseKey = RecipeStableKeys.contentKey(base);
        assertNotEquals(baseKey, RecipeStableKeys.contentKey(reorderedInputs));
        assertNotEquals(baseKey, RecipeStableKeys.contentKey(reorderedOutputs));
        assertNotEquals(baseKey, RecipeStableKeys.contentKey(longer));
        assertNotEquals(baseKey, RecipeStableKeys.contentKey(noFlag));
        assertNotEquals(baseKey, RecipeStableKeys.contentKey(fuel));
        assertEquals("test:order", RecipeStableKeys.recipeKey(base));
        assertTrue(RecipeStableKeys.catalogKey(new RecipeCatalog("cat", 1L, List.of(base), List.of()))
                .startsWith("cat@1#"));
    }

    @Test
    void catalogKeyIsOrderIndependentAndIgnoresDiagnosticsButTracksCatalogIdRevisionAndContent() {
        Recipe a = RecipeCatalogModelTest.Fixtures.recipe("test:a");
        Recipe b = RecipeCatalogModelTest.Fixtures.variant("test:b", "source2", 55);
        RecipeCatalog c1 = new RecipeCatalog("cat", 3L, List.of(b, a), List.of());
        RecipeCatalog c2 = new RecipeCatalog("cat", 3L, List.of(a, b), List.of());
        assertEquals(RecipeStableKeys.catalogKey(c1), RecipeStableKeys.catalogKey(c2));
        assertTrue(RecipeStableKeys.catalogKey(c1).matches("cat@3#[0-9a-f]{64}"));
        assertNotEquals(RecipeStableKeys.catalogKey(c1),
                RecipeStableKeys.catalogKey(new RecipeCatalog("cat2", 3L, List.of(a, b), List.of())));
        assertNotEquals(RecipeStableKeys.catalogKey(c1),
                RecipeStableKeys.catalogKey(new RecipeCatalog("cat", 4L, List.of(a, b), List.of())));
        Recipe aChanged = RecipeCatalogModelTest.Fixtures.variant("test:a", "source", 99);
        assertNotEquals(RecipeStableKeys.catalogKey(c1),
                RecipeStableKeys.catalogKey(new RecipeCatalog("cat", 3L, List.of(aChanged, b), List.of())));
        var diag = RecipeModelDiagnostics.invalid("source_invalid", "test:a", Map.of());
        assertEquals(RecipeStableKeys.catalogKey(c1),
                RecipeStableKeys.catalogKey(new RecipeCatalog("cat", 3L, List.of(b, a), List.of(diag))));
        assertThrows(NullPointerException.class, () -> RecipeStableKeys.catalogKey(null));
        assertThrows(NullPointerException.class, () -> RecipeStableKeys.recipeKey(null));
    }
}
