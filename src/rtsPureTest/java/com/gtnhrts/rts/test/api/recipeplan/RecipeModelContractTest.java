package com.gtnhrts.rts.test.api.recipeplan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.FuelSpec;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeConditions;
import com.gtnhrts.rts.api.recipe.RecipeFlag;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.recipe.RecipeSource;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class RecipeModelContractTest {

    private static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot", 0, "");
    private static final ItemKey COPPER = ItemKey.of("minecraft:copper_ingot", 0, "");
    private static final FluidKey WATER = FluidKey.of("water", "");

    @Test
    void recipeIdParseAndCanonicalRoundTrip() {
        RecipeId id = RecipeId.parse("gt:assembler/iron_plate");
        assertEquals("gt:assembler/iron_plate", id.value());
        assertEquals(id.value(), id.canonical());
        assertEquals(id, RecipeId.parse(id.canonical()));
        assertEquals(id, new RecipeId(id.canonical()));

        assertThrows(IllegalArgumentException.class, () -> RecipeId.parse("missing_separator"));
        assertThrows(IllegalArgumentException.class, () -> RecipeId.parse(":path"));
        assertThrows(IllegalArgumentException.class, () -> RecipeId.parse("ns:"));
        assertThrows(IllegalArgumentException.class, () -> RecipeId.parse("ns:a:b"));
        assertThrows(IllegalArgumentException.class, () -> RecipeId.parse("ns:bad path"));
        assertThrows(NullPointerException.class, () -> RecipeId.parse(null));
        assertThrows(NullPointerException.class, () -> new RecipeId(null));
    }

    @Test
    void recipeEnumOrdersAreFrozen() {
        assertEquals(List.of("CRAFTING", "SMELTING", "MACHINE", "SMELTERY", "LINE", "CUSTOM"),
                Arrays.stream(RecipeKind.values()).map(Enum::name).toList());
        assertEquals(List.of("RECYCLE", "DISASSEMBLY", "PASSIVE_LINE", "MANUAL_ONLY"),
                Arrays.stream(RecipeFlag.values()).map(Enum::name).toList());
        assertEquals(List.of("CONSUME", "TOOL", "CATALYST", "CIRCUIT"),
                Arrays.stream(IngredientUse.values()).map(Enum::name).toList());
        assertEquals(List.of("PRIMARY", "EXTRA"),
                Arrays.stream(OutputRole.values()).map(Enum::name).toList());
    }

    @Test
    void outputSpecGuaranteedBoundary() {
        OutputSpec primary = new OutputSpec(IRON, null, 1, 10_000, OutputRole.PRIMARY);
        OutputSpec extra = new OutputSpec(null, WATER, 250, 10_000, OutputRole.EXTRA);
        assertTrue(primary.guaranteed());
        assertTrue(extra.guaranteed());
        assertTrue(new OutputSpec(IRON, null, 1, 10_000, OutputRole.EXTRA).guaranteed());
    }

    @Test
    void outputSpecChanceNotGuaranteed() {
        OutputSpec primary = new OutputSpec(IRON, null, 1, 9_999, OutputRole.PRIMARY);
        OutputSpec extra = new OutputSpec(null, WATER, 100, 0, OutputRole.EXTRA);
        assertFalse(primary.guaranteed());
        assertFalse(extra.guaranteed());
        assertFalse(new OutputSpec(IRON, null, 1, 1, OutputRole.PRIMARY).guaranteed());
    }

    @Test
    void outputSpecExactlyOneKind() {
        OutputSpec item = new OutputSpec(IRON, null, 2, 0, OutputRole.PRIMARY);
        OutputSpec fluid = new OutputSpec(null, WATER, 1_000, 5_000, OutputRole.EXTRA);
        assertEquals(IRON, item.item());
        assertEquals(WATER, fluid.fluid());

        assertThrows(IllegalArgumentException.class,
                () -> new OutputSpec(IRON, WATER, 1, 10_000, OutputRole.PRIMARY));
        assertThrows(IllegalArgumentException.class,
                () -> new OutputSpec(null, null, 1, 10_000, OutputRole.PRIMARY));
        assertThrows(IllegalArgumentException.class,
                () -> new OutputSpec(IRON, null, 0, 10_000, OutputRole.PRIMARY));
        assertThrows(IllegalArgumentException.class,
                () -> new OutputSpec(IRON, null, -1, 10_000, OutputRole.PRIMARY));
        assertThrows(IllegalArgumentException.class,
                () -> new OutputSpec(IRON, null, 1, -1, OutputRole.PRIMARY));
        assertThrows(IllegalArgumentException.class,
                () -> new OutputSpec(IRON, null, 1, 10_001, OutputRole.PRIMARY));
        assertThrows(NullPointerException.class,
                () -> new OutputSpec(IRON, null, 1, 10_000, null));
    }

    @Test
    void recipeRejectsMultiplePrimary() {
        OutputSpec primaryA = new OutputSpec(IRON, null, 1, 10_000, OutputRole.PRIMARY);
        OutputSpec primaryB = new OutputSpec(COPPER, null, 1, 5_000, OutputRole.PRIMARY);
        OutputSpec extra = new OutputSpec(null, WATER, 100, 5_000, OutputRole.EXTRA);

        assertThrows(IllegalArgumentException.class, () -> recipe("gt:bad/two_primary",
                List.of(consume(COPPER, 2)), List.of(primaryA, primaryB), Set.of(), null));
        Recipe valid = recipe("gt:ok/primary_plus_extras",
                List.of(consume(COPPER, 2)), List.of(primaryA, extra), Set.of(), null);
        assertEquals(List.of(primaryA, extra), valid.outputs());
    }

    @Test
    void ingredientAcceptsCrossKindAlternatives() {
        ArrayList<ItemKey> items = new ArrayList<>(List.of(IRON, COPPER));
        ArrayList<FluidKey> fluids = new ArrayList<>(List.of(WATER));
        Ingredient ingredient = new Ingredient(items, fluids, 1, IngredientUse.CONSUME, 0, 0, 0);
        items.clear();
        fluids.clear();

        assertEquals(List.of(IRON, COPPER), ingredient.anyOfItems());
        assertEquals(List.of(WATER), ingredient.anyOfFluids());
        assertThrows(UnsupportedOperationException.class, () -> ingredient.anyOfItems().add(IRON));
        assertThrows(UnsupportedOperationException.class, () -> ingredient.anyOfFluids().add(WATER));

        Ingredient itemOnly = new Ingredient(List.of(IRON), List.of(), 1, IngredientUse.CONSUME, 0, 0, 0);
        Ingredient fluidOnly = new Ingredient(List.of(), List.of(WATER), 1, IngredientUse.CONSUME, 0, 0, 0);
        assertEquals(1, itemOnly.anyOfItems().size());
        assertEquals(1, fluidOnly.anyOfFluids().size());

        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(), List.of(), 1, IngredientUse.CONSUME, 0, 0, 0));
        assertThrows(NullPointerException.class,
                () -> new Ingredient(List.of((ItemKey) null), List.of(), 1, IngredientUse.CONSUME, 0, 0, 0));
        assertThrows(NullPointerException.class,
                () -> new Ingredient(null, List.of(), 1, IngredientUse.CONSUME, 0, 0, 0));
        assertThrows(NullPointerException.class,
                () -> new Ingredient(List.of(), null, 1, IngredientUse.CONSUME, 0, 0, 0));
    }

    @Test
    void batchQuantumMustDivideCount() {
        Ingredient divisible = new Ingredient(List.of(IRON), List.of(), 8, IngredientUse.CONSUME, 0, 4, 0);
        assertEquals(4, divisible.batchQuantum());
        assertEquals(8, divisible.count());
        assertEquals(0, new Ingredient(List.of(IRON), List.of(), 7, IngredientUse.CONSUME, 0, 0, 0).batchQuantum());

        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 7, IngredientUse.CONSUME, 0, 5, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 7, IngredientUse.CONSUME, 0, 8, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 7, IngredientUse.CONSUME, 0, -1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 0, IngredientUse.CONSUME, 0, 0, 0));
        Ingredient tool = new Ingredient(List.of(IRON), List.of(), 12, IngredientUse.TOOL, 0, 0, 2);
        assertEquals(12, tool.count());
        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 12, IngredientUse.TOOL, 0, 5, 2));
    }

    @Test
    void toolAndCatalystAreNotConsumed() {
        Ingredient toolNoDurability = new Ingredient(List.of(IRON), List.of(), 0, IngredientUse.TOOL, 0, 0, 0);
        Ingredient tool = new Ingredient(List.of(IRON), List.of(), 0, IngredientUse.TOOL, 0, 0, 4);
        Ingredient catalystNoDurability = new Ingredient(
                List.of(IRON), List.of(), 2, IngredientUse.CATALYST, 0, 0, 0);
        Ingredient catalystWithDurability = new Ingredient(
                List.of(IRON), List.of(), 2, IngredientUse.CATALYST, 0, 0, 3);
        assertEquals(IngredientUse.TOOL, tool.use());
        assertEquals(4, tool.toolUsesPerBatch());
        assertEquals(0, toolNoDurability.toolUsesPerBatch());
        assertEquals(IngredientUse.CATALYST, catalystNoDurability.use());
        assertEquals(3, catalystWithDurability.toolUsesPerBatch());

        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 0, IngredientUse.TOOL, 0, 0, -1));
        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 2, IngredientUse.CATALYST, 0, 0, -1));
        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 0, IngredientUse.TOOL, 1, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 2, IngredientUse.CATALYST, 1, 0, 3));

        Ingredient circuit = new Ingredient(List.of(IRON), List.of(), 0, IngredientUse.CIRCUIT, 0, 0, 0);
        assertEquals(0, circuit.count());
        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 1, IngredientUse.CIRCUIT, 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 1, IngredientUse.CONSUME, 0, 0, 1));

        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 0, IngredientUse.CIRCUIT, 1, 0, 0));
    }

    @Test
    void chanceConsumptionProvisionsWorstCase() {
        Ingredient chanced = new Ingredient(List.of(IRON), List.of(), 5, IngredientUse.CONSUME, 5_000, 1, 0);
        assertEquals(5_000, chanced.consumeChanceBp());
        assertEquals(5, chanced.count());
        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 5, IngredientUse.CONSUME, -1, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new Ingredient(List.of(IRON), List.of(), 5, IngredientUse.CONSUME, 10_001, 0, 0));
        Ingredient certain = new Ingredient(List.of(IRON), List.of(), 5, IngredientUse.CONSUME, 10_000, 0, 0);
        Ingredient never = new Ingredient(List.of(IRON), List.of(), 5, IngredientUse.CONSUME, 0, 0, 0);
        assertEquals(10_000, certain.consumeChanceBp());
        assertEquals(0, never.consumeChanceBp());
    }

    @Test
    void recipeConditionsValidateRangesAndCopy() {
        ArrayList<ItemKey> controllers = new ArrayList<>(List.of(IRON, COPPER));
        LinkedHashSet<String> machines = new LinkedHashSet<>(List.of("gt.assembler", "gt.circuit_assembler"));
        RecipeConditions conditions = new RecipeConditions(
                2, 1_700, true, 4, controllers, machines, true, true);
        controllers.clear();
        machines.clear();

        assertEquals(List.of(IRON, COPPER), conditions.controllerAnyOf());
        assertEquals(List.of("gt.assembler", "gt.circuit_assembler"), List.copyOf(conditions.allowedMachineIds()));
        assertThrows(UnsupportedOperationException.class, () -> conditions.controllerAnyOf().add(IRON));
        assertThrows(UnsupportedOperationException.class, () -> conditions.allowedMachineIds().add("x"));
        assertEquals(-1, new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false).requiredCircuit());

        assertThrows(IllegalArgumentException.class,
                () -> new RecipeConditions(-1, 0, false, -1, List.of(), Set.of(), false, false));
        assertThrows(IllegalArgumentException.class,
                () -> new RecipeConditions(0, -1, false, -1, List.of(), Set.of(), false, false));
        assertThrows(IllegalArgumentException.class,
                () -> new RecipeConditions(0, 0, false, -2, List.of(), Set.of(), false, false));
        assertThrows(IllegalArgumentException.class,
                () -> new RecipeConditions(0, 0, false, -1, List.of(), Set.of(""), false, false));
        assertThrows(NullPointerException.class,
                () -> new RecipeConditions(0, 0, false, -1, null, Set.of(), false, false));
        assertThrows(NullPointerException.class,
                () -> new RecipeConditions(0, 0, false, -1, List.of(), null, false, false));
    }

    @Test
    void fuelSpecRequiresAlternativeAndPositiveBurn() {
        ArrayList<ItemKey> items = new ArrayList<>(List.of(IRON));
        ArrayList<FluidKey> fluids = new ArrayList<>(List.of(WATER));
        FuelSpec fuel = new FuelSpec(items, fluids, 2, 40, false);
        items.clear();
        fluids.clear();
        assertEquals(List.of(IRON), fuel.anyOfItems());
        assertEquals(List.of(WATER), fuel.anyOfFluids());
        assertFalse(fuel.residualAllowed());
        assertThrows(UnsupportedOperationException.class, () -> fuel.anyOfItems().add(COPPER));

        assertThrows(IllegalArgumentException.class,
                () -> new FuelSpec(List.of(), List.of(), 1, 1, true));
        assertThrows(IllegalArgumentException.class,
                () -> new FuelSpec(List.of(IRON), List.of(), 0, 1, true));
        assertThrows(IllegalArgumentException.class,
                () -> new FuelSpec(List.of(IRON), List.of(), 1, 0, true));
        assertThrows(NullPointerException.class,
                () -> new FuelSpec(null, List.of(), 1, 1, true));
        assertThrows(NullPointerException.class,
                () -> new FuelSpec(List.of((ItemKey) null), List.of(), 1, 1, true));
    }

    @Test
    void recipeCopiesCollectionsAndValidatesShape() {
        ArrayList<Ingredient> inputs = new ArrayList<>(List.of(consume(COPPER, 2), consume(IRON, 1)));
        ArrayList<OutputSpec> outputs = new ArrayList<>(List.of(
                new OutputSpec(IRON, null, 1, 10_000, OutputRole.PRIMARY),
                new OutputSpec(null, WATER, 100, 5_000, OutputRole.EXTRA)));
        LinkedHashSet<RecipeFlag> flags = new LinkedHashSet<>(List.of(RecipeFlag.RECYCLE, RecipeFlag.MANUAL_ONLY));
        FuelSpec fuel = new FuelSpec(List.of(IRON), List.of(), 1, 20, true);
        Recipe recipe = new Recipe(RecipeId.parse("gt:test/copied"), "gt", RecipeKind.MACHINE,
                "gt.assembler", inputs, outputs, plainConditions(), fuel, 100, flags);
        inputs.clear();
        outputs.clear();
        flags.clear();

        assertEquals(2, recipe.inputs().size());
        assertEquals(2, recipe.outputs().size());
        assertEquals(List.of(RecipeFlag.RECYCLE, RecipeFlag.MANUAL_ONLY), List.copyOf(recipe.flags()));
        assertEquals(fuel, recipe.fuel());
        assertThrows(UnsupportedOperationException.class, () -> recipe.inputs().add(consume(IRON, 1)));
        assertThrows(UnsupportedOperationException.class, () -> recipe.outputs().clear());
        assertThrows(UnsupportedOperationException.class, () -> recipe.flags().add(RecipeFlag.DISASSEMBLY));

        Recipe noFuel = recipe("gt:test/no_fuel", List.of(consume(IRON, 1)),
                List.of(new OutputSpec(IRON, null, 1, 10_000, OutputRole.PRIMARY)), Set.of(), null);
        assertEquals(null, noFuel.fuel());

        assertThrows(IllegalArgumentException.class, () -> recipe("gt:bad/duration", List.of(consume(IRON, 1)),
                List.of(new OutputSpec(IRON, null, 1, 10_000, OutputRole.PRIMARY)), Set.of(), null, -1,
                "gt"));
        assertThrows(IllegalArgumentException.class, () -> new Recipe(RecipeId.parse("gt:x/y"), "",
                RecipeKind.MACHINE, "gt.assembler", List.of(), List.of(), plainConditions(), null, 0, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new Recipe(RecipeId.parse("gt:x/y"), "gt",
                RecipeKind.MACHINE, "", List.of(), List.of(), plainConditions(), null, 0, Set.of()));
        assertThrows(NullPointerException.class, () -> new Recipe(null, "gt", RecipeKind.MACHINE,
                "gt.assembler", List.of(), List.of(), plainConditions(), null, 0, Set.of()));
        assertThrows(NullPointerException.class, () -> new Recipe(RecipeId.parse("gt:x/y"), "gt", null,
                "gt.assembler", List.of(), List.of(), plainConditions(), null, 0, Set.of()));
        assertThrows(NullPointerException.class, () -> new Recipe(RecipeId.parse("gt:x/y"), "gt", RecipeKind.MACHINE,
                "gt.assembler", List.of(), List.of(), null, null, 0, Set.of()));
        assertThrows(NullPointerException.class, () -> new Recipe(RecipeId.parse("gt:x/y"), "gt", RecipeKind.MACHINE,
                "gt.assembler", null, List.of(), plainConditions(), null, 0, Set.of()));
        assertThrows(NullPointerException.class, () -> new Recipe(RecipeId.parse("gt:x/y"), "gt", RecipeKind.MACHINE,
                "gt.assembler", List.of(), null, plainConditions(), null, 0, Set.of()));
        assertThrows(NullPointerException.class, () -> new Recipe(RecipeId.parse("gt:x/y"), "gt", RecipeKind.MACHINE,
                "gt.assembler", List.of(), List.of(), plainConditions(), null, 0, null));
        assertThrows(NullPointerException.class, () -> new Recipe(RecipeId.parse("gt:x/y"), "gt", RecipeKind.MACHINE,
                "gt.assembler", List.of(), List.of(), plainConditions(), null, 0,
                Collections.singleton((RecipeFlag) null)));
    }

    @Test
    void recipeCatalogLookupsAndDiagnostics() {
        Recipe a = recipe("gt:test/a", List.of(consume(COPPER, 2)),
                List.of(new OutputSpec(IRON, null, 1, 10_000, OutputRole.PRIMARY)), Set.of(), null);
        Recipe b = recipe("gt:test/b", List.of(consume(IRON, 1)),
                List.of(new OutputSpec(null, WATER, 1_000, 10_000, OutputRole.PRIMARY),
                        new OutputSpec(IRON, null, 1, 5_000, OutputRole.EXTRA)), Set.of(), null);
        PlanDiagnostic diagnostic = new PlanDiagnostic("RTS-PLAN-002", PlanSeverity.ERROR,
                "plan.diag.test", Map.<String, Object>of("k", "v"), -1, "");
        ArrayList<Recipe> recipeList = new ArrayList<>(List.of(b, a));
        ArrayList<PlanDiagnostic> diagnosticList = new ArrayList<>(List.of(diagnostic));
        RecipeCatalog catalog = new RecipeCatalog("catalog", 7L, recipeList, diagnosticList);
        recipeList.clear();
        diagnosticList.clear();

        assertEquals("catalog", catalog.catalogId());
        assertEquals(7L, catalog.revision());
        assertEquals(List.of(b, a), catalog.recipes());
        assertEquals(List.of(diagnostic), catalog.diagnostics());
        assertEquals(List.of(b, a), catalog.byOutput(IRON));
        assertEquals(List.of(b), catalog.byOutput(WATER));
        assertEquals(List.of(), catalog.byOutput(COPPER));
        assertEquals(Optional.of(a), catalog.byId(a.id()));
        assertEquals(Optional.of(b), catalog.byId(b.id()));
        assertEquals(Optional.empty(), catalog.byId(RecipeId.parse("gt:test/missing")));
        assertThrows(UnsupportedOperationException.class, () -> catalog.recipes().clear());
        assertThrows(UnsupportedOperationException.class, () -> catalog.diagnostics().clear());
        assertThrows(UnsupportedOperationException.class, () -> catalog.byOutput(IRON).clear());
        assertThrows(NullPointerException.class, () -> catalog.byOutput(null));
        assertThrows(NullPointerException.class, () -> catalog.byId(null));
        assertThrows(IllegalArgumentException.class,
                () -> new RecipeCatalog("", 0, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new RecipeCatalog("catalog", -1, List.of(), List.of()));
        assertThrows(NullPointerException.class,
                () -> new RecipeCatalog("catalog", 0, null, List.of()));
        assertThrows(NullPointerException.class,
                () -> new RecipeCatalog("catalog", 0, List.of(), null));
    }

    @Test
    void recipeSourceContractPreservesAvailabilityAndRevision() {
        RecipeCatalog catalog = new RecipeCatalog("empty", 3L, List.of(), List.of());
        RecipeSource source = new RecipeSource() {
            @Override
            public String sourceId() {
                return "test.source";
            }

            @Override
            public long revision() {
                return 3L;
            }

            @Override
            public boolean available() {
                return true;
            }

            @Override
            public RecipeCatalog read() {
                return catalog;
            }
        };
        assertEquals("test.source", source.sourceId());
        assertEquals(3L, source.revision());
        assertTrue(source.available());
        assertEquals(catalog, source.read());
    }

    private static Ingredient consume(ItemKey key, int count) {
        return new Ingredient(List.of(key), List.of(), count, IngredientUse.CONSUME, 0, 0, 0);
    }

    private static RecipeConditions plainConditions() {
        return new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false);
    }

    private static Recipe recipe(String id, List<Ingredient> inputs, List<OutputSpec> outputs,
            Set<RecipeFlag> flags, FuelSpec fuel) {
        return recipe(id, inputs, outputs, flags, fuel, 0, "gt");
    }

    private static Recipe recipe(String id, List<Ingredient> inputs, List<OutputSpec> outputs,
            Set<RecipeFlag> flags, FuelSpec fuel, int durationTicks, String sourceId) {
        return new Recipe(RecipeId.parse(id), sourceId, RecipeKind.MACHINE, "gt.assembler",
                inputs, outputs, plainConditions(), fuel, durationTicks, flags);
    }
}
