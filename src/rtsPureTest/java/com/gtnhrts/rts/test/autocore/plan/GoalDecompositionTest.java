package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.machine.*;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.autocore.plan.core.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class GoalDecompositionTest {

    @Test
    void stockSatisfiedGoalIsReadyWithoutStages() {
        ItemKey copper = PlanFixtures.item("copper");
        PlanCoreDraft draft = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(copper, 3), PlanFixtures.stock(copper, 5), List.of(), List.of()));
        assertEquals(SearchOutcome.READY, draft.outcome());
        assertTrue(draft.stages().isEmpty());
        assertTrue(draft.edges().isEmpty());
        assertEquals(Map.of(copper, 3), draft.baseResourcesUsed());
        assertTrue(draft.failures().isEmpty());
    }

    @Test
    void noRouteExhaustsWithFactualFailureEvidence() {
        ItemKey iron = PlanFixtures.item("iron");
        PlanCoreDraft draft = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(iron, 2), Map.of(), List.of(), List.of()));
        assertEquals(SearchOutcome.EXHAUSTED, draft.outcome());
        assertTrue(draft.stages().isEmpty());
        assertTrue(draft.edges().isEmpty());
        assertTrue(draft.baseResourcesUsed().isEmpty());
        assertFalse(draft.failures().isEmpty());
        assertTrue(draft.failures().stream().anyMatch(f -> f.resource().equals(iron)
                && f.required() == 2));
    }

    @Test
    void infeasiblePinIsExhaustedAndCatalogErrorIsUnsupported() {
        ItemKey iron = PlanFixtures.item("iron");
        Recipe recipe = PlanFixtures.recipe("r:iron", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(PlanFixtures.item("ore"), 1)),
                List.of(PlanFixtures.guaranteed(iron, 1)));
        PlanPolicy pinned = PlanFixtures.policy(PlanMode.AUTO,
                Map.of(iron, RecipeId.parse("r:missing")), false, true, false);
        PlanCoreDraft pinDraft = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(iron, 1), PlanFixtures.stock(PlanFixtures.item("ore"), 4),
                PlanFixtures.catalog(recipe), List.of(PlanFixtures.station("s1")), pinned));
        assertEquals(SearchOutcome.EXHAUSTED, pinDraft.outcome());
        assertTrue(pinDraft.failures().stream().anyMatch(f -> f.routeRejects()
                .contains(com.gtnhrts.rts.autocore.recipe.direction.RouteRejectionReason.PIN_INFEASIBLE)));

        PlanDiagnostic catalogError = PlanCoreDiagnostics.diagnostic(
                PlanCoreDiagnostics.UNSUPPORTED, PlanSeverity.ERROR, "catalog_failed", "catalog",
                Map.of());
        RecipeCatalog broken = new RecipeCatalog("cat", 1L, List.of(recipe), List.of(catalogError));
        PlanCoreDraft unsupported = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(iron, 1), PlanFixtures.stock(PlanFixtures.item("ore"), 4),
                broken, List.of(PlanFixtures.station("s1")), PlanFixtures.policy()));
        assertEquals(SearchOutcome.UNSUPPORTED, unsupported.outcome());
        assertTrue(unsupported.failures().isEmpty());
        assertTrue(unsupported.stages().isEmpty());
        assertTrue(unsupported.diagnostics().contains(catalogError));
    }

    @Test
    void stockIsConsumedBeforeSingleBatchProductionAndSurplusIsNotForced() {
        ItemKey product = PlanFixtures.item("product");
        ItemKey ore = PlanFixtures.item("ore");
        Recipe recipe = PlanFixtures.recipe("r:make", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(ore, 2)),
                List.of(PlanFixtures.guaranteed(product, 4)));
        PlanCoreDraft draft = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 5), PlanFixtures.stock(product, 2, ore, 10),
                List.of(recipe), List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.READY, draft.outcome());
        assertEquals(1, draft.stages().size());
        PlanStage stage = draft.stages().get(0);
        assertEquals(1, stage.batches());
        assertEquals(0, stage.index());
        assertEquals("s0:r:make:" + product.canonical(), stage.stageId());
        assertEquals(Map.of(product, 4), stage.guaranteedOutputs());
        assertEquals(Map.of(ore, 2), stage.consumed());
        assertEquals(Map.of(product, 2, ore, 2), draft.baseResourcesUsed());
        assertTrue(draft.edges().isEmpty());
        assertTrue(draft.failures().isEmpty());
    }

    @Test
    void observationUnknownIsUnsupportedBeforeAnyRoute() {
        Observation unknown = new Observation(1L, 1L, "test", Confidence.UNKNOWN);
        PlanCoreDraft draft = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(PlanFixtures.item("x"), 1), Map.of(), PlanFixtures.catalog(), List.of(),
                PlanFixtures.policy(), PlanBudget.standard(), unknown));
        assertEquals(SearchOutcome.UNSUPPORTED, draft.outcome());
        assertTrue(draft.stages().isEmpty());
        assertTrue(draft.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-001")));
    }
}

final class PlanFixtures {

    private PlanFixtures() {
    }

    static String goodGroup() {
        return "group:all";
    }

    static ItemKey item(String name) {
        return ItemKey.of("test:" + name, 0, "");
    }

    static FluidKey fluid(String name) {
        return FluidKey.of("test:" + name, "");
    }

    static Map<ResourceKey, Integer> stock(Object... pairs) {
        LinkedHashMap<ResourceKey, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((ResourceKey) pairs[i], (Integer) pairs[i + 1]);
        }
        return map;
    }

    static Ingredient consume(ItemKey key, int count) {
        return new Ingredient(List.of(key), List.of(), count, IngredientUse.CONSUME, 10_000, 0, 0);
    }

    static Ingredient consumeAny(List<ItemKey> items, int count, int chanceBp, int quantum) {
        return new Ingredient(items, List.of(), count, IngredientUse.CONSUME, chanceBp, quantum, 0);
    }

    static Ingredient consumeAnyFluid(List<FluidKey> fluids, int count) {
        return new Ingredient(List.of(), fluids, count, IngredientUse.CONSUME, 10_000, 0, 0);
    }

    static Ingredient consumeEither(List<ItemKey> items, List<FluidKey> fluids, int count) {
        return new Ingredient(items, fluids, count, IngredientUse.CONSUME, 10_000, 0, 0);
    }

    static Ingredient tool(ItemKey key, int usesPerBatch) {
        return new Ingredient(List.of(key), List.of(), 1, IngredientUse.TOOL, 0, 0, usesPerBatch);
    }

    static Ingredient catalyst(ItemKey key) {
        return new Ingredient(List.of(key), List.of(), 1, IngredientUse.CATALYST, 0, 0, 0);
    }

    static Ingredient circuit(ItemKey key) {
        return new Ingredient(List.of(key), List.of(), 0, IngredientUse.CIRCUIT, 0, 0, 0);
    }

    static OutputSpec guaranteed(ItemKey key, int count) {
        return new OutputSpec(key, null, count, 10_000, OutputRole.PRIMARY);
    }

    static OutputSpec guaranteedExtra(ItemKey key, int count) {
        return new OutputSpec(key, null, count, 10_000, OutputRole.EXTRA);
    }

    static OutputSpec chanced(ItemKey key, int count, int chanceBp) {
        return new OutputSpec(key, null, count, chanceBp,
                chanceBp == 10_000 ? OutputRole.PRIMARY : OutputRole.EXTRA);
    }

    static OutputSpec fluidGuaranteed(FluidKey key, int count) {
        return new OutputSpec(null, key, count, 10_000, OutputRole.PRIMARY);
    }

    static Recipe recipe(String id, String group, List<Ingredient> inputs, List<OutputSpec> outputs) {
        return recipeWith(id, group, RecipeKind.MACHINE, inputs, outputs,
                new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false),
                null, Set.of());
    }

    static Recipe recipeWith(String id, String group, RecipeKind kind, List<Ingredient> inputs,
            List<OutputSpec> outputs, RecipeConditions conditions, FuelSpec fuel,
            Set<RecipeFlag> flags) {
        return new Recipe(RecipeId.parse(id), "test", kind, group, inputs, outputs, conditions,
                fuel, 10, flags);
    }

    static RecipeCatalog catalog(Recipe... recipes) {
        return new RecipeCatalog("cat", 1L, List.of(recipes), List.of());
    }

    static Station station(String id) {
        return station(id, goodGroup());
    }

    static Station station(String id, String group) {
        return station(id, group, 2, Evidence.CONFIRMED, TriState.YES, TriState.YES, true,
                Set.of(1, 2), false, 16, 16);
    }

    static Station station(String id, String group, int tier, Evidence evidence,
            TriState structure, TriState maintenance, boolean powered, Set<Integer> circuits,
            boolean cleanroom, int itemIn, int itemOut) {
        WorldPos pos = new WorldPos(0, new BlockPos(0, 64, 0));
        MachineSpec spec = new MachineSpec("machine:" + id, group,
                EnumSet.allOf(RecipeKind.class), 9, 100_000, true, true, itemIn, itemOut, 16,
                16, 1_000_000, 1_000_000);
        MachineCapability capability = new MachineCapability(tier, 0, cleanroom, circuits,
                itemIn, itemOut, 16, 16, 1_000_000, powered, Set.of(group), evidence);
        Observation observation = new Observation(1L, 1L, "test", Confidence.OBSERVED);
        return new Station(new StationId(id), pos, spec, capability, structure, maintenance,
                false, Set.of(), observation);
    }

    static PlanPolicy policy() {
        return policy(PlanMode.AUTO, Map.of(), false, true, false);
    }

    static PlanPolicy policy(PlanMode mode, Map<ResourceKey, RecipeId> pins, boolean allowRecycle,
            boolean allowChancedTarget, boolean allowUnverifiedStation) {
        return new PlanPolicy(mode, pins, allowRecycle, allowChancedTarget,
                allowUnverifiedStation, List.of(CostTerm.RECIPE_ID), "v1");
    }

    static PlanRequest request(Goal goal, Map<ResourceKey, Integer> stock, List<Recipe> recipes,
            List<Station> stations) {
        return request(goal, stock, catalog(recipes.toArray(Recipe[]::new)), stations, policy());
    }

    static PlanRequest request(Goal goal, Map<ResourceKey, Integer> stock, RecipeCatalog catalog,
            List<Station> stations, PlanPolicy policy) {
        return request(goal, stock, catalog, stations, policy, PlanBudget.standard(),
                new Observation(10L, 1L, "test", Confidence.OBSERVED));
    }

    static PlanRequest request(Goal goal, Map<ResourceKey, Integer> stock, RecipeCatalog catalog,
            List<Station> stations, PlanPolicy policy, PlanBudget budget,
            Observation observation) {
        PortTopology topology = new PortTopology("topo", 1L, List.of(), Map.of(), List.of(),
                observation);
        return new PlanRequest(new PlanId("request:" + goal.key().canonical()), 1L, 1L, goal, stock,
                observation, catalog, stations, topology, policy, budget);
    }
}
