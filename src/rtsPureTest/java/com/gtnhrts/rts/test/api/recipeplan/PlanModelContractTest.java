package com.gtnhrts.rts.test.api.recipeplan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.MachineCapability;
import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.CostTerm;
import com.gtnhrts.rts.api.plan.EdgeKind;
import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanEdge;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanMode;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.PlanService;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.plan.ShortageCause;
import com.gtnhrts.rts.api.plan.ShortageProof;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.WorldPos;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

final class PlanModelContractTest {

    private static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot", 0, "");
    private static final ItemKey COPPER = ItemKey.of("minecraft:copper_ingot", 0, "");
    private static final FluidKey WATER = FluidKey.of("water", "");
    private static final Observation OBSERVATION = new Observation(10L, 1L, "test.plan", Confidence.CONFIRMED);
    private static final WorldPos POS = new WorldPos(0, new BlockPos(1, 64, 2));
    private static final PortTopology TOPOLOGY = new PortTopology("topology", 1L, List.of(), Map.of(), List.of(), OBSERVATION);
    private static final PlanId PLAN_ID = new PlanId("plan-1");
    private static final Goal GOAL = new Goal(IRON, 4);

    @Test
    void planEnumOrdersAreFrozen() {
        assertEquals(List.of("AUTO", "MANUAL_TREE", "PROJECTION"),
                Arrays.stream(PlanMode.values()).map(Enum::name).toList());
        assertEquals(List.of("PIN", "RECYCLE", "TINKERS", "MATERIAL", "DURATION", "MACHINE_TIER", "RECIPE_ID"),
                Arrays.stream(CostTerm.values()).map(Enum::name).toList());
        assertEquals(List.of("READY", "NO_SOLUTION", "BUDGET_EXHAUSTED", "CANCELLED", "STALE", "UNSUPPORTED",
                        "WAITING_FOR_SELECTION"),
                Arrays.stream(PlanStatus.values()).map(Enum::name).toList());
        assertEquals(List.of("MATERIAL", "TOOL", "SHARED_PORT", "BATCH_SEQUENCE"),
                Arrays.stream(EdgeKind.values()).map(Enum::name).toList());
        assertEquals(List.of("UNVERIFIED_STATION", "RECYCLE", "PROBABILISTIC", "SHARED_PORT", "FLUID",
                        "TOOL_REPLACEMENT", "BOUND_STATION"),
                Arrays.stream(StageFlag.values()).map(Enum::name).toList());
        assertEquals(List.of("NO_RECIPE", "NO_MACHINE", "MISSING_CAPABILITY", "MISSING_CIRCUIT", "MISSING_TOOL",
                        "MISSING_FUEL", "ONLY_RECYCLE", "DISABLED_BY_PIN", "CYCLE", "BATCH_QUANTUM"),
                Arrays.stream(ShortageCause.values()).map(Enum::name).toList());
        assertEquals(List.of("INFO", "WARN", "ERROR"),
                Arrays.stream(PlanSeverity.values()).map(Enum::name).toList());
    }

    @Test
    void planBudgetStandardIsFrozen() {
        assertEquals(new PlanBudget(48, 120_000, 6_000L, 2_048, 300, 64), PlanBudget.standard());
        assertEquals(48, PlanBudget.standard().maxDepth());
        assertEquals(120_000, PlanBudget.standard().maxNodes());
        assertEquals(6_000L, PlanBudget.standard().maxMillis());
        assertEquals(2_048, PlanBudget.standard().maxStages());
        assertEquals(300, PlanBudget.standard().maxCandidatesPerNode());
        assertEquals(64, PlanBudget.standard().maxAlternativesPerIngredient());
    }

    @Test
    void planBudgetAllowsZeroButRejectsNegative() {
        PlanBudget zero = new PlanBudget(0, 0, 0L, 0, 0, 0);
        assertEquals(0, zero.maxDepth());
        assertEquals(0L, zero.maxMillis());
        assertThrows(IllegalArgumentException.class, () -> new PlanBudget(-1, 0, 0L, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new PlanBudget(0, -1, 0L, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new PlanBudget(0, 0, -1L, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new PlanBudget(0, 0, 0L, -1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new PlanBudget(0, 0, 0L, 0, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new PlanBudget(0, 0, 0L, 0, 0, -1));
    }

    @Test
    void planPolicyDefaultsAndValidation() {
        List<CostTerm> defaultOrder = List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS,
                CostTerm.MATERIAL, CostTerm.DURATION, CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID);
        PlanPolicy defaults = new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false, defaultOrder, "v1");
        assertEquals(PlanMode.AUTO, defaults.mode());
        assertTrue(defaults.pins().isEmpty());
        assertFalse(defaults.allowRecycle());
        assertTrue(defaults.allowChancedTarget());
        assertFalse(defaults.allowUnverifiedStation());
        assertEquals(defaultOrder, defaults.costOrder());
        assertEquals("v1", defaults.tieBreakVersion());

        HashMap<ResourceKey, RecipeId> pins = new LinkedHashMap<>();
        pins.put(IRON, RecipeId.parse("gt:test/pinned_iron"));
        pins.put(WATER, RecipeId.parse("gt:test/pinned_water"));
        ArrayList<CostTerm> customOrder = new ArrayList<>(List.of(CostTerm.MATERIAL, CostTerm.PIN, CostTerm.RECIPE_ID));
        PlanPolicy custom = new PlanPolicy(PlanMode.MANUAL_TREE, pins, true, false, true, customOrder, "v1");
        pins.clear();
        customOrder.clear();
        assertEquals(List.of(IRON, WATER), List.copyOf(custom.pins().keySet()));
        assertEquals(List.of(CostTerm.MATERIAL, CostTerm.PIN, CostTerm.RECIPE_ID), custom.costOrder());
        assertThrows(UnsupportedOperationException.class, () -> custom.pins().put(IRON, RecipeId.parse("gt:x/y")));
        assertThrows(UnsupportedOperationException.class, () -> custom.costOrder().add(CostTerm.DURATION));

        assertThrows(IllegalArgumentException.class,
                () -> new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false, List.of(), "v1"));
        assertThrows(IllegalArgumentException.class,
                () -> new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false,
                        List.of(CostTerm.PIN, CostTerm.PIN, CostTerm.RECIPE_ID), "v1"));
        assertThrows(IllegalArgumentException.class,
                () -> new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false,
                        List.of(CostTerm.RECIPE_ID, CostTerm.DURATION), "v1"));
        assertThrows(IllegalArgumentException.class,
                () -> new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false, defaultOrder, "v2"));
        assertThrows(NullPointerException.class,
                () -> new PlanPolicy(null, Map.of(), false, true, false, defaultOrder, "v1"));
        assertThrows(NullPointerException.class,
                () -> new PlanPolicy(PlanMode.AUTO, null, false, true, false, defaultOrder, "v1"));
        assertThrows(NullPointerException.class,
                () -> new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false, null, "v1"));
        assertThrows(NullPointerException.class,
                () -> new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false, defaultOrder, null));
        HashMap<ResourceKey, RecipeId> nullKey = new HashMap<>();
        nullKey.put(null, RecipeId.parse("gt:test/pin"));
        assertThrows(NullPointerException.class,
                () -> new PlanPolicy(PlanMode.AUTO, nullKey, false, true, false, defaultOrder, "v1"));
        HashMap<ResourceKey, RecipeId> nullValue = new HashMap<>();
        nullValue.put(IRON, null);
        assertThrows(NullPointerException.class,
                () -> new PlanPolicy(PlanMode.AUTO, nullValue, false, true, false, defaultOrder, "v1"));
        ArrayList<CostTerm> nullTerm = new ArrayList<>();
        nullTerm.add(CostTerm.RECIPE_ID);
        nullTerm.add(null);
        assertThrows(NullPointerException.class,
                () -> new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false, nullTerm, "v1"));
    }

    @Test
    void goalRequiresPositiveAmount() {
        Goal goal = new Goal(IRON, 1);
        assertEquals(IRON, goal.key());
        assertEquals(1, goal.amount());
        assertThrows(IllegalArgumentException.class, () -> new Goal(IRON, 0));
        assertThrows(IllegalArgumentException.class, () -> new Goal(IRON, -1));
        assertThrows(NullPointerException.class, () -> new Goal(null, 1));
    }

    @Test
    void planIdAndEdgeValidation() {
        PlanId id = new PlanId("plan:1");
        assertEquals("plan:1", id.value());
        assertThrows(IllegalArgumentException.class, () -> new PlanId(""));
        assertThrows(NullPointerException.class, () -> new PlanId(null));

        PlanEdge edge = new PlanEdge(0, 1, IRON, 2, EdgeKind.MATERIAL);
        assertEquals(0, edge.fromStage());
        assertEquals(1, edge.toStage());
        assertEquals(IRON, edge.resource());
        assertEquals(2, edge.amount());
        assertEquals(EdgeKind.MATERIAL, edge.kind());
        assertThrows(IllegalArgumentException.class, () -> new PlanEdge(-1, 1, IRON, 2, EdgeKind.MATERIAL));
        assertThrows(IllegalArgumentException.class, () -> new PlanEdge(0, -1, IRON, 2, EdgeKind.MATERIAL));
        assertThrows(IllegalArgumentException.class, () -> new PlanEdge(0, 1, IRON, 0, EdgeKind.MATERIAL));
        assertThrows(IllegalArgumentException.class, () -> new PlanEdge(0, 1, IRON, -1, EdgeKind.MATERIAL));
        assertThrows(NullPointerException.class, () -> new PlanEdge(0, 1, null, 1, EdgeKind.TOOL));
        assertThrows(NullPointerException.class, () -> new PlanEdge(0, 1, IRON, 1, null));
    }

    @Test
    void planStageCopiesCollectionsAndValidates() {
        LinkedHashMap<ResourceKey, Integer> consumed = new LinkedHashMap<>();
        consumed.put(COPPER, 2);
        consumed.put(IRON, 1);
        LinkedHashMap<ResourceKey, Integer> guaranteed = new LinkedHashMap<>();
        guaranteed.put(IRON, 4);
        LinkedHashMap<ResourceKey, Integer> chanced = new LinkedHashMap<>();
        chanced.put(WATER, 500);
        ArrayList<ItemKey> tools = new ArrayList<>(List.of(IRON));
        LinkedHashSet<PortId> ports = new LinkedHashSet<>(List.of(new PortId("out-2"), new PortId("in-1")));
        LinkedHashSet<StageFlag> flags = new LinkedHashSet<>(List.of(StageFlag.FLUID, StageFlag.PROBABILISTIC));
        StationId stationId = new StationId("gt.assembler@0:1,64,2");
        PlanStage stage = new PlanStage(0, "stage-0", RecipeId.parse("gt:test/plate"), 2,
                consumed, guaranteed, chanced, tools, 7, Optional.of(stationId), ports, flags);
        consumed.clear();
        guaranteed.clear();
        chanced.clear();
        tools.clear();
        ports.clear();
        flags.clear();

        assertEquals(0, stage.index());
        assertEquals("stage-0", stage.stageId());
        assertEquals(2, stage.batches());
        assertEquals(List.of(COPPER, IRON), List.copyOf(stage.consumed().keySet()));
        assertEquals(4, stage.guaranteedOutputs().get(IRON));
        assertEquals(500, stage.chancedOutputs().get(WATER));
        assertEquals(List.of(IRON), stage.tools());
        assertEquals(7, stage.toolUses());
        assertEquals(Optional.of(stationId), stage.preferredStation());
        assertEquals(List.of(new PortId("out-2"), new PortId("in-1")), List.copyOf(stage.requiredPorts()));
        assertEquals(List.of(StageFlag.FLUID, StageFlag.PROBABILISTIC), List.copyOf(stage.flags()));
        assertThrows(UnsupportedOperationException.class, () -> stage.consumed().put(IRON, 9));
        assertThrows(UnsupportedOperationException.class, () -> stage.guaranteedOutputs().clear());
        assertThrows(UnsupportedOperationException.class, () -> stage.chancedOutputs().clear());
        assertThrows(UnsupportedOperationException.class, () -> stage.tools().clear());
        assertThrows(UnsupportedOperationException.class, () -> stage.requiredPorts().clear());
        assertThrows(UnsupportedOperationException.class, () -> stage.flags().clear());

        PlanStage minimal = new PlanStage(1, "s1", RecipeId.parse("gt:x/y"), 1,
                Map.of(), Map.of(), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        assertEquals(1, minimal.index());
        assertTrue(minimal.preferredStation().isEmpty());

        assertThrows(IllegalArgumentException.class, () -> stage(0, "s", 0, Map.of(), 0, Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> stage(-1, "s", 1, Map.of(), 0, Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> stage(0, "", 1, Map.of(), 0, Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> stage(0, "s", 1, Map.of(), -1, Optional.empty()));
        assertThrows(NullPointerException.class, () -> stage(0, null, 1, Map.of(), 0, Optional.empty()));
        assertThrows(NullPointerException.class, () -> stage(0, "s", 1, null, 0, Optional.empty()));
        assertThrows(NullPointerException.class, () -> stage(0, "s", 1, Map.of(), 0, null));
        assertThrows(IllegalArgumentException.class, () -> new PlanStage(0, "s", RecipeId.parse("gt:x/y"), 1,
                Map.of(IRON, -1), Map.of(), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of()));
        assertThrows(NullPointerException.class, () -> new PlanStage(0, "s", RecipeId.parse("gt:x/y"), 1,
                Map.of(), Map.of(), Map.of(), List.of(), 0, Optional.empty(), null, Set.of()));
        assertThrows(NullPointerException.class, () -> new PlanStage(0, "s", RecipeId.parse("gt:x/y"), 1,
                Map.of(), Map.of(), Map.of(), List.of(), 0, Optional.empty(), Set.of(), null));
        HashMap<ResourceKey, Integer> nullKey = new HashMap<>();
        nullKey.put(null, 1);
        assertThrows(NullPointerException.class, () -> new PlanStage(0, "s", RecipeId.parse("gt:x/y"), 1,
                nullKey, Map.of(), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of()));
        assertThrows(NullPointerException.class, () -> stage(0, "s", 1, Map.of(), 0, Optional.empty(),
                new LinkedHashSet<>(Arrays.asList(StageFlag.FLUID, null)), Set.of()));
    }

    @Test
    void planStatusControlsStagesAndShortages() {
        PlanStage stage = validStage();
        ShortageProof proof = validProof();

        Plan ready = new Plan(PLAN_ID, 1L, 2L, PlanStatus.READY, GOAL, "in", "pol", "plan", null,
                List.of(stage), List.of(new PlanEdge(0, 0, IRON, 1, EdgeKind.MATERIAL)),
                Map.of(IRON, 1), List.of(), List.of(), 3L, 4L);
        assertEquals(PlanStatus.READY, ready.status());
        Plan readyFromStock = planWith(PlanStatus.READY, List.of(), List.of());
        assertTrue(readyFromStock.stages().isEmpty());

        Plan noSolution = planWith(PlanStatus.NO_SOLUTION, List.of(), List.of(proof));
        assertEquals(List.of(proof), noSolution.shortages());
        assertEquals(PlanStatus.BUDGET_EXHAUSTED, planWith(PlanStatus.BUDGET_EXHAUSTED, List.of(), List.of()).status());
        assertEquals(PlanStatus.CANCELLED, planWith(PlanStatus.CANCELLED, List.of(), List.of()).status());
        assertEquals(PlanStatus.STALE, planWith(PlanStatus.STALE, List.of(), List.of()).status());
        assertEquals(PlanStatus.UNSUPPORTED, planWith(PlanStatus.UNSUPPORTED, List.of(), List.of()).status());
        assertEquals(PlanStatus.WAITING_FOR_SELECTION,
                planWith(PlanStatus.WAITING_FOR_SELECTION, List.of(), List.of()).status());

        assertThrows(IllegalArgumentException.class, () -> planWith(PlanStatus.BUDGET_EXHAUSTED, List.of(stage), List.of()));
        assertThrows(IllegalArgumentException.class, () -> planWith(PlanStatus.CANCELLED, List.of(stage), List.of()));
        assertThrows(IllegalArgumentException.class, () -> planWith(PlanStatus.STALE, List.of(stage), List.of()));
        assertThrows(IllegalArgumentException.class, () -> planWith(PlanStatus.UNSUPPORTED, List.of(stage), List.of()));
        assertThrows(IllegalArgumentException.class, () -> planWith(PlanStatus.WAITING_FOR_SELECTION, List.of(stage), List.of()));
        assertThrows(IllegalArgumentException.class, () -> planWith(PlanStatus.NO_SOLUTION, List.of(stage), List.of()));
        assertThrows(IllegalArgumentException.class, () -> planWith(PlanStatus.READY, List.of(), List.of(proof)));
        assertThrows(IllegalArgumentException.class, () -> planWith(PlanStatus.BUDGET_EXHAUSTED, List.of(), List.of(proof)));
        assertThrows(IllegalArgumentException.class, () -> planWith(PlanStatus.CANCELLED, List.of(), List.of(proof)));
    }

    @Test
    void planCopiesCollectionsAndAllowsNullablePreview() {
        ArrayList<PlanStage> stages = new ArrayList<>(List.of(validStage()));
        ArrayList<PlanEdge> edges = new ArrayList<>(List.of(new PlanEdge(0, 0, IRON, 2, EdgeKind.MATERIAL)));
        LinkedHashMap<ResourceKey, Integer> base = new LinkedHashMap<>();
        base.put(IRON, 2);
        base.put(WATER, 10);
        ArrayList<ShortageProof> shortages = new ArrayList<>();
        ArrayList<PlanDiagnostic> diagnostics = new ArrayList<>();
        PlanId preview = new PlanId("preview-1");
        Plan plan = new Plan(PLAN_ID, 3L, 4L, PlanStatus.READY, GOAL, "in", "pol", "hash", preview,
                stages, edges, base, shortages, diagnostics, 11L, 22L);
        stages.clear();
        edges.clear();
        base.clear();
        shortages.add(validProof());
        diagnostics.add(diag("RTS-PLAN-006", PlanSeverity.WARN, -1));

        assertEquals(preview, plan.previewOf());
        assertEquals(1, plan.stages().size());
        assertEquals(1, plan.edges().size());
        assertEquals(List.of(IRON, WATER), List.copyOf(plan.baseResourcesUsed().keySet()));
        assertTrue(plan.shortages().isEmpty());
        assertTrue(plan.diagnostics().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> plan.stages().clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.edges().clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.baseResourcesUsed().clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.shortages().add(validProof()));
        assertThrows(UnsupportedOperationException.class, () -> plan.diagnostics().add(validProofDiagnostic()));

        assertThrows(IllegalArgumentException.class, () -> new Plan(PLAN_ID, -1L, 0L, PlanStatus.READY, GOAL,
                "i", "p", "h", null, List.of(), List.of(), Map.of(), List.of(), List.of(), 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new Plan(PLAN_ID, 0L, -1L, PlanStatus.READY, GOAL,
                "i", "p", "h", null, List.of(), List.of(), Map.of(), List.of(), List.of(), 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new Plan(PLAN_ID, 0L, 0L, PlanStatus.READY, GOAL,
                "i", "p", "h", null, List.of(), List.of(), Map.of(), List.of(), List.of(), -1L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new Plan(PLAN_ID, 0L, 0L, PlanStatus.READY, GOAL,
                "i", "p", "h", null, List.of(), List.of(), Map.of(), List.of(), List.of(), 0L, -1L));
        assertThrows(IllegalArgumentException.class, () -> new Plan(PLAN_ID, 0L, 0L, PlanStatus.READY, GOAL,
                "i", "p", "h", null, List.of(), List.of(), Map.of(IRON, -1), List.of(), List.of(), 0L, 0L));
        assertThrows(NullPointerException.class, () -> new Plan(null, 0L, 0L, PlanStatus.READY, GOAL,
                "i", "p", "h", null, List.of(), List.of(), Map.of(), List.of(), List.of(), 0L, 0L));
        assertThrows(NullPointerException.class, () -> new Plan(PLAN_ID, 0L, 0L, null, GOAL,
                "i", "p", "h", null, List.of(), List.of(), Map.of(), List.of(), List.of(), 0L, 0L));
        assertThrows(NullPointerException.class, () -> new Plan(PLAN_ID, 0L, 0L, PlanStatus.READY, null,
                "i", "p", "h", null, List.of(), List.of(), Map.of(), List.of(), List.of(), 0L, 0L));
        assertThrows(NullPointerException.class, () -> new Plan(PLAN_ID, 0L, 0L, PlanStatus.READY, GOAL,
                null, "p", "h", null, List.of(), List.of(), Map.of(), List.of(), List.of(), 0L, 0L));
        assertThrows(NullPointerException.class, () -> new Plan(PLAN_ID, 0L, 0L, PlanStatus.READY, GOAL,
                "i", "p", "h", null, List.of(), null, Map.of(), List.of(), List.of(), 0L, 0L));
        assertThrows(NullPointerException.class, () -> new Plan(PLAN_ID, 0L, 0L, PlanStatus.READY, GOAL,
                "i", "p", "h", null, List.of(), List.of(), null, List.of(), List.of(), 0L, 0L));
    }

    @Test
    void planRequestCapturesSnapshotAndValidatesStock() {
        RecipeCatalog catalog = new RecipeCatalog("catalog", 1L, List.of(), List.of());
        PlanPolicy policy = policy();
        PlanBudget budget = PlanBudget.standard();
        Station station = station();
        ArrayList<Station> stations = new ArrayList<>(List.of(station));
        LinkedHashMap<ResourceKey, Integer> stock = new LinkedHashMap<>();
        stock.put(IRON, 5);
        stock.put(WATER, 1_000);
        PlanRequest request = new PlanRequest(new PlanId("request-1"), 7L, 8L,
                new Goal(IRON, 4), stock, OBSERVATION, catalog, stations, TOPOLOGY, policy, budget);
        stock.clear();
        stations.clear();

        assertEquals(new PlanId("request-1"), request.requestId());
        assertEquals(7L, request.generation());
        assertEquals(8L, request.worldRevision());
        assertEquals(new Goal(IRON, 4), request.goal());
        assertEquals(List.of(IRON, WATER), List.copyOf(request.confirmedStock().keySet()));
        assertEquals(5, request.confirmedStock().get(IRON));
        assertEquals(List.of(station), request.stations());
        assertSame(catalog, request.catalog());
        assertSame(policy, request.policy());
        assertSame(budget, request.budget());
        assertEquals(TOPOLOGY, request.topology());
        assertEquals(OBSERVATION, request.observation());
        assertThrows(UnsupportedOperationException.class, () -> request.confirmedStock().clear());
        assertThrows(UnsupportedOperationException.class, () -> request.stations().clear());

        assertThrows(IllegalArgumentException.class, () -> new PlanRequest(new PlanId("r"), 0L, 0L,
                new Goal(IRON, 1), Map.of(IRON, -1), OBSERVATION, catalog, List.of(), TOPOLOGY, policy, budget));
        assertThrows(IllegalArgumentException.class, () -> new PlanRequest(new PlanId("r"), -1L, 0L,
                new Goal(IRON, 1), Map.of(), OBSERVATION, catalog, List.of(), TOPOLOGY, policy, budget));
        assertThrows(IllegalArgumentException.class, () -> new PlanRequest(new PlanId("r"), 0L, -1L,
                new Goal(IRON, 1), Map.of(), OBSERVATION, catalog, List.of(), TOPOLOGY, policy, budget));
        assertThrows(NullPointerException.class, () -> new PlanRequest(null, 0L, 0L,
                new Goal(IRON, 1), Map.of(), OBSERVATION, catalog, List.of(), TOPOLOGY, policy, budget));
        assertThrows(NullPointerException.class, () -> new PlanRequest(new PlanId("r"), 0L, 0L,
                null, Map.of(), OBSERVATION, catalog, List.of(), TOPOLOGY, policy, budget));
        assertThrows(NullPointerException.class, () -> new PlanRequest(new PlanId("r"), 0L, 0L,
                new Goal(IRON, 1), null, OBSERVATION, catalog, List.of(), TOPOLOGY, policy, budget));
        assertThrows(NullPointerException.class, () -> new PlanRequest(new PlanId("r"), 0L, 0L,
                new Goal(IRON, 1), Map.of(), null, catalog, List.of(), TOPOLOGY, policy, budget));
        assertThrows(NullPointerException.class, () -> new PlanRequest(new PlanId("r"), 0L, 0L,
                new Goal(IRON, 1), Map.of(), OBSERVATION, null, List.of(), TOPOLOGY, policy, budget));
        assertThrows(NullPointerException.class, () -> new PlanRequest(new PlanId("r"), 0L, 0L,
                new Goal(IRON, 1), Map.of(), OBSERVATION, catalog, null, TOPOLOGY, policy, budget));
        assertThrows(NullPointerException.class, () -> new PlanRequest(new PlanId("r"), 0L, 0L,
                new Goal(IRON, 1), Map.of(), OBSERVATION, catalog, List.of(), null, policy, budget));
        assertThrows(NullPointerException.class, () -> new PlanRequest(new PlanId("r"), 0L, 0L,
                new Goal(IRON, 1), Map.of(), OBSERVATION, catalog, List.of(), TOPOLOGY, null, budget));
        assertThrows(NullPointerException.class, () -> new PlanRequest(new PlanId("r"), 0L, 0L,
                new Goal(IRON, 1), Map.of(), OBSERVATION, catalog, List.of(), TOPOLOGY, policy, null));
        HashMap<ResourceKey, Integer> nullKey = new HashMap<>();
        nullKey.put(null, 1);
        assertThrows(NullPointerException.class, () -> new PlanRequest(new PlanId("r"), 0L, 0L,
                new Goal(IRON, 1), nullKey, OBSERVATION, catalog, List.of(), TOPOLOGY, policy, budget));
        HashMap<ResourceKey, Integer> nullValue = new HashMap<>();
        nullValue.put(IRON, null);
        assertThrows(NullPointerException.class, () -> new PlanRequest(new PlanId("r"), 0L, 0L,
                new Goal(IRON, 1), nullValue, OBSERVATION, catalog, List.of(), TOPOLOGY, policy, budget));
    }

    @Test
    void shortageProofCarriesCauseAndCopiesEvidence() {
        ArrayList<RecipeId> routes = new ArrayList<>(List.of(RecipeId.parse("gt:test/a"), RecipeId.parse("gt:test/b")));
        ArrayList<ResourceKey> alternatives = new ArrayList<>(List.of(COPPER, WATER));
        ArrayList<String> steps = new ArrayList<>(List.of("no_route", "checked_candidate"));
        ShortageProof proof = new ShortageProof(IRON, 4, 1, ShortageCause.MISSING_TOOL, routes, alternatives, steps);
        routes.clear();
        alternatives.clear();
        steps.clear();

        assertEquals(IRON, proof.resource());
        assertEquals(4, proof.required());
        assertEquals(1, proof.available());
        assertEquals(ShortageCause.MISSING_TOOL, proof.cause());
        assertEquals(List.of(RecipeId.parse("gt:test/a"), RecipeId.parse("gt:test/b")), proof.routesConsidered());
        assertEquals(List.of(COPPER, WATER), proof.alternatives());
        assertEquals(List.of("no_route", "checked_candidate"), proof.proofSteps());
        assertThrows(UnsupportedOperationException.class, () -> proof.routesConsidered().clear());
        assertThrows(UnsupportedOperationException.class, () -> proof.alternatives().clear());
        assertThrows(UnsupportedOperationException.class, () -> proof.proofSteps().clear());

        ShortageProof zero = new ShortageProof(IRON, 0, 0, ShortageCause.NO_RECIPE, List.of(), List.of(), List.of());
        assertEquals(0, zero.required());
        assertThrows(IllegalArgumentException.class,
                () -> new ShortageProof(IRON, -1, 0, ShortageCause.NO_RECIPE, List.of(), List.of(), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new ShortageProof(IRON, 0, -1, ShortageCause.NO_RECIPE, List.of(), List.of(), List.of()));
        assertThrows(NullPointerException.class,
                () -> new ShortageProof(null, 0, 0, ShortageCause.NO_RECIPE, List.of(), List.of(), List.of()));
        assertThrows(NullPointerException.class,
                () -> new ShortageProof(IRON, 0, 0, null, List.of(), List.of(), List.of()));
        assertThrows(NullPointerException.class,
                () -> new ShortageProof(IRON, 0, 0, ShortageCause.NO_RECIPE, null, List.of(), List.of()));
        assertThrows(NullPointerException.class,
                () -> new ShortageProof(IRON, 0, 0, ShortageCause.NO_RECIPE, List.of(), null, List.of()));
        assertThrows(NullPointerException.class,
                () -> new ShortageProof(IRON, 0, 0, ShortageCause.NO_RECIPE, List.of(), List.of(), null));
        assertThrows(NullPointerException.class,
                () -> new ShortageProof(IRON, 0, 0, ShortageCause.NO_RECIPE, List.of(),
                        List.of(), new ArrayList<>(Arrays.asList("ok", null))));
    }

    @Test
    void planDiagnosticCopiesArgsAndAllowsGlobalStageIndex() {
        LinkedHashMap<String, Object> args = new LinkedHashMap<>();
        args.put("b", 2);
        args.put("a", "x");
        PlanDiagnostic diagnostic = new PlanDiagnostic("RTS-PLAN-016", PlanSeverity.WARN,
                "plan.diag.test", args, -1, "");
        args.clear();

        assertEquals("RTS-PLAN-016", diagnostic.code());
        assertEquals(PlanSeverity.WARN, diagnostic.severity());
        assertEquals("plan.diag.test", diagnostic.messageKey());
        assertEquals(List.of("b", "a"), List.copyOf(diagnostic.args().keySet()));
        assertEquals(2, diagnostic.args().get("b"));
        assertEquals("x", diagnostic.args().get("a"));
        assertEquals(-1, diagnostic.stageIndex());
        assertEquals("", diagnostic.nodeKey());
        assertThrows(UnsupportedOperationException.class, () -> diagnostic.args().put("c", 3));

        PlanDiagnostic staged = new PlanDiagnostic("RTS-PLAN-010", PlanSeverity.INFO,
                "plan.diag.stage", Map.of(), 2, "node-2");
        assertEquals(2, staged.stageIndex());
        assertEquals("node-2", staged.nodeKey());
        assertThrows(IllegalArgumentException.class, () -> new PlanDiagnostic("", PlanSeverity.INFO,
                "plan.diag.x", Map.of(), 0, ""));
        assertThrows(IllegalArgumentException.class, () -> new PlanDiagnostic("RTS-PLAN-010", PlanSeverity.INFO,
                "", Map.of(), 0, ""));
        assertThrows(IllegalArgumentException.class, () -> new PlanDiagnostic("RTS-PLAN-010", PlanSeverity.INFO,
                "plan.diag.x", Map.of(), -2, ""));
        assertThrows(IllegalArgumentException.class, () -> new PlanDiagnostic("RTS-PLAN-010", PlanSeverity.INFO,
                "plan.diag.x", Map.of("", 1), 0, ""));
        assertThrows(NullPointerException.class, () -> new PlanDiagnostic(null, PlanSeverity.INFO,
                "plan.diag.x", Map.of(), 0, ""));
        assertThrows(NullPointerException.class, () -> new PlanDiagnostic("RTS-PLAN-010", null,
                "plan.diag.x", Map.of(), 0, ""));
        assertThrows(NullPointerException.class, () -> new PlanDiagnostic("RTS-PLAN-010", PlanSeverity.INFO,
                null, Map.of(), 0, ""));
        assertThrows(NullPointerException.class, () -> new PlanDiagnostic("RTS-PLAN-010", PlanSeverity.INFO,
                "plan.diag.x", null, 0, ""));
        assertThrows(NullPointerException.class, () -> new PlanDiagnostic("RTS-PLAN-010", PlanSeverity.INFO,
                "plan.diag.x", Map.of(), 0, null));
        HashMap<String, Object> nullKey = new HashMap<>();
        nullKey.put(null, 1);
        assertThrows(NullPointerException.class, () -> new PlanDiagnostic("RTS-PLAN-010", PlanSeverity.INFO,
                "plan.diag.x", nullKey, 0, ""));
        HashMap<String, Object> nullValue = new HashMap<>();
        nullValue.put("a", null);
        assertThrows(NullPointerException.class, () -> new PlanDiagnostic("RTS-PLAN-010", PlanSeverity.INFO,
                "plan.diag.x", nullValue, 0, ""));
    }

    @Test
    void planServiceDeclaresFrozenOperations() throws NoSuchMethodException {
        Set<String> names = Arrays.stream(PlanService.class.getDeclaredMethods())
                .map(Method::getName).collect(Collectors.toSet());
        assertEquals(Set.of("preview", "submit", "status", "cancel"), names);
        assertEquals(Plan.class, PlanService.class.getMethod("preview", PlanRequest.class).getReturnType());
        assertEquals(Plan.class,
                PlanService.class.getMethod("submit", PlanRequest.class, PlanId.class).getReturnType());
        assertEquals(PlanStatus.class, PlanService.class.getMethod("status", PlanId.class).getReturnType());
        assertEquals(void.class, PlanService.class.getMethod("cancel", PlanId.class).getReturnType());
    }

    private static Plan planWith(PlanStatus status, List<PlanStage> stages, List<ShortageProof> shortages) {
        return new Plan(PLAN_ID, 1L, 2L, status, GOAL, "in", "pol", "plan", null,
                stages, List.of(), Map.of(), shortages, List.of(), 0L, 0L);
    }

    private static PlanStage validStage() {
        return new PlanStage(0, "stage-0", RecipeId.parse("gt:test/a"), 1,
                Map.<ResourceKey, Integer>of(COPPER, 2),
                Map.<ResourceKey, Integer>of(IRON, 1), Map.of(), List.of(), 0,
                Optional.empty(), Set.of(), Set.of());
    }

    private static PlanStage stage(int index, String stageId, int batches, Map<ResourceKey, Integer> consumed,
            int toolUses, Optional<StationId> station) {
        return new PlanStage(index, stageId, RecipeId.parse("gt:test/a"), batches, consumed, Map.of(), Map.of(),
                List.of(), toolUses, station, Set.of(), Set.of());
    }

    private static PlanStage stage(int index, String stageId, int batches, Map<ResourceKey, Integer> consumed,
            int toolUses, Optional<StationId> station, Set<StageFlag> flags, Set<PortId> ports) {
        return new PlanStage(index, stageId, RecipeId.parse("gt:test/a"), batches, consumed, Map.of(), Map.of(),
                List.of(), toolUses, station, ports, flags);
    }

    private static ShortageProof validProof() {
        return new ShortageProof(IRON, 4, 1, ShortageCause.NO_RECIPE,
                List.of(RecipeId.parse("gt:test/a")), List.of(COPPER), List.of("no_recipe"));
    }

    private static PlanDiagnostic diag(String code, PlanSeverity severity, int stageIndex) {
        return new PlanDiagnostic(code, severity, "plan.diag.test", Map.of(), stageIndex, "");
    }

    private static PlanDiagnostic validProofDiagnostic() {
        return diag("RTS-PLAN-003", PlanSeverity.ERROR, -1);
    }

    private static PlanPolicy policy() {
        return new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false,
                List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL,
                        CostTerm.DURATION, CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID), "v1");
    }

    private static Station station() {
        MachineSpec spec = new MachineSpec("gt.assembler", "gt.assembler", Set.of(RecipeKind.MACHINE),
                5, 4_500, true, true, 4, 4, 2, 2, 16_000, 16_000);
        MachineCapability capability = new MachineCapability(4, 2_700, true, Set.of(1, 4),
                4, 4, 2, 2, 16_000, true, Set.of("gt.assembler"), Evidence.CONFIRMED);
        return new Station(new StationId("gt.assembler@0:1,64,2"), POS, spec, capability,
                TriState.YES, TriState.YES, true, Set.of(), OBSERVATION);
    }
}
