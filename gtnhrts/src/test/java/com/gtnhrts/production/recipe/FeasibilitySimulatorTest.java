package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.FeasibilitySimulator.Gap;
import com.gtnhrts.production.recipe.FeasibilitySimulator.Rejection;
import com.gtnhrts.production.recipe.FeasibilitySimulator.SimulationResult;
import com.gtnhrts.production.recipe.FeasibilitySimulator.Status;
import com.gtnhrts.production.recipe.FeasibilitySimulator.Truncation;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FeasibilitySimulator v1 的单元测试：三态、环、合法拆粒、站点/电压条件、可获取维度门、可达性排序、
 * 预算截断=UNKNOWN、残缺树与缺口、以及 witness 走现有 replay 的兼容性。
 */
class FeasibilitySimulatorTest {
    private static final String ASSEMBLER = "gt.recipe.assembler";
    private static final String MACERATOR = "gt.recipe.macerator";
    private static final String CENTRIFUGE = "gt.recipe.centrifuge";
    private static final String BENDER = "gt.recipe.bender";
    private static final String EBF = "gt.recipe.blastfurnace";
    private static final String FLUID_EXTRACTOR = "gt.recipe.fluidextractor";
    private static final String FLUID_SOLIDIFIER = "gt.recipe.fluidsolidifier";

    private final Map<ItemKey, List<RecipeStep>> recipes = new LinkedHashMap<>();
    private final IRecipeSource source = key -> recipes.getOrDefault(key, List.of());

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private RecipeStep add(RecipeStep step) {
        recipes.computeIfAbsent(step.primaryOutput, ignored -> new ArrayList<>()).add(step);
        return step;
    }

    private RecipeStep craft(String id, ItemKey output, int amount, IngredientSpec... inputs) {
        return add(new RecipeStep(id, RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, Arrays.asList(inputs), List.of(), false, output, amount, List.of()));
    }

    private RecipeStep machine(String id, String machineId, ItemKey output, int amount, int minTier,
                               int requiredCircuit, int requiredHeat, boolean cleanroom, IngredientSpec... inputs) {
        return add(new RecipeStep(id, RecipeStep.Kind.GT_MACHINE, machineId, minTier, requiredCircuit,
                requiredHeat, cleanroom, false, 10000, 20, Arrays.asList(inputs), List.of(), false,
                output, amount, List.of()));
    }

    private RecipeStep machineWithExtras(String id, String machineId, ItemKey output, int amount, int minTier,
                                         List<RecipeStep.ItemAmount> extras, IngredientSpec... inputs) {
        return add(new RecipeStep(id, RecipeStep.Kind.GT_MACHINE, machineId, minTier, -1,
                0, false, false, 10000, 20, Arrays.asList(inputs), List.of(), false,
                output, amount, extras));
    }

    private static WorldStation lv(String machineId) {
        return lv(0, machineId);
    }

    private static WorldStation lv(int x, String machineId) {
        return WorldStation.gtMachine(new BlockPos3(x, 64, 0), machineId, "LV", 1, 0, -1);
    }

    private static WorldStation hv(String machineId) {
        return WorldStation.gtMachine(new BlockPos3(1, 64, 0), machineId, "HV", 3, 0, -1);
    }

    private static WorldStation ebf(int tier, int heat, boolean cleanroom) {
        return WorldStation.gtMultiblock(new BlockPos3(0, 64, 0), EBF, "EBF", tier, 1000, heat, cleanroom,
                List.of(), List.of(new BlockPos3(1, 64, 0)), List.of(new BlockPos3(-1, 64, 0)),
                List.of(), List.of());
    }

    private static WorldStation singleBlock(String machineId, String displayName, List<String> extraMachineIds) {
        return new WorldStation(new BlockPos3(0, 64, 0), StationType.GT_SINGLEBLOCK, machineId, displayName,
                1, 0, -1, 0, false, extraMachineIds, List.of(), List.of(), List.of(), List.of());
    }

    private static FeasibilitySimulator.Options options() {
        FeasibilitySimulator.Options o = new FeasibilitySimulator.Options();
        o.maxVoltageTier = 8;
        o.accessibleDimensions = new LinkedHashSet<>(List.of("Overworld"));
        o.maxNodes = 2000;
        o.maxTimeMs = 5000L;
        return o;
    }

    private static final class Gather {
        final Set<String> dims;
        final int tier;

        Gather(Set<String> dims, int tier) {
            this.dims = dims;
            this.tier = tier;
        }
    }

    private static FeasibilitySimulator.GatherProvider provider(Map<ItemKey, Gather> spec) {
        return new FeasibilitySimulator.GatherProvider() {
            @Override
            public Set<String> gatherDimensions(ItemKey item) {
                Gather g = spec.get(item);
                return g == null ? null : g.dims;
            }

            @Override
            public int gatherTier(ItemKey item) {
                Gather g = spec.get(item);
                return g == null ? 0 : g.tier;
            }
        };
    }

    private SimulationResult simulate(ItemKey target, int count, Map<ItemKey, Integer> stock,
                                      List<WorldStation> stations, FeasibilitySimulator.Options opts) {
        return FeasibilitySimulator.simulate(target, count, stock, stations, source, opts, () -> false);
    }

    private SimulationResult simulate(ItemKey target, int count, Map<ItemKey, Integer> stock,
                                      List<WorldStation> stations) {
        return simulate(target, count, stock, stations, options());
    }

    private static boolean hasRejection(SimulationResult result, Rejection.Reason reason) {
        for (Rejection r : result.rejections) if (r.reason == reason) return true;
        return false;
    }

    private static Rejection rejection(SimulationResult result, Rejection.Reason reason) {
        for (Rejection r : result.rejections) if (r.reason == reason) return r;
        return null;
    }

    private static List<Gap> gapsOfKind(SimulationResult result, Gap.Kind kind) {
        List<Gap> out = new ArrayList<>();
        for (Gap g : result.gaps) if (g.kind == kind) out.add(g);
        return out;
    }

    private ProductionPlan replay(SimulationResult result, Map<ItemKey, Integer> stock,
                                  List<WorldStation> stations, boolean injectGaps) {
        return FeasibilitySimulator.replayWitness(result, stock, stations, source, null, null,
                () -> false, injectGaps);
    }

    // ------------------------------------------------------------------
    // 1) stock-backed chain / witness shape / replay
    // ------------------------------------------------------------------

    @Test
    void stockBackedChainIsFeasibleReplayableAndReplaysThroughExistingSolver() {
        ItemKey target = ItemKey.of("test:widget");
        ItemKey core = ItemKey.of("test:core");
        ItemKey ingot = ItemKey.of("test:ingot");
        machine("make-widget", ASSEMBLER, target, 1, 1, -1, 0, false, consumed(core, 1));
        machine("make-core", MACERATOR, core, 1, 1, -1, 0, false, consumed(ingot, 2));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(ingot, 2);
        List<WorldStation> stations = List.of(lv(0, ASSEMBLER), lv(1, MACERATOR));

        SimulationResult result = simulate(target, 1, stock, stations);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertTrue(result.feasible());
        assertTrue(result.replayable());
        assertFalse(result.hasGatherGaps());
        assertTrue(result.gaps.isEmpty());
        assertNotNull(result.witness);
        assertNull(result.partialTree);
        assertEquals(1, result.witness.requiredCount);
        assertEquals(0, result.witness.fromStockCount);
        assertEquals("make-widget", result.witness.recipe.recipeId);
        assertEquals(1, result.witness.children.size());
        RecipeTreeNode coreNode = result.witness.children.get(0);
        assertEquals(core, coreNode.item);
        assertEquals("make-core", coreNode.recipe.recipeId);
        assertEquals(1, coreNode.batches);
        RecipeTreeNode ingotNode = coreNode.children.get(0);
        assertEquals(ingot, ingotNode.item);
        assertNull(ingotNode.recipe);
        assertFalse(ingotNode.missing);
        assertEquals(2, ingotNode.fromStockCount);
        assertFalse(result.stats.truncated);
        assertEquals(0, result.stockCovered);
        assertEquals(1, result.needed());

        ProductionPlan plan = replay(result, stock, stations, false);
        assertNotNull(plan, "witness must replay through PlanDiagnostics.replaySource + solveSelectedRoute");
        assertTrue(plan.success, plan.summary);
        assertEquals(2, plan.stages.size(), "expected 2 real stages from replay: " + plan.stages);
        boolean sawMacerator = false;
        boolean sawAssembler = false;
        for (ProductionPlan.PlannedStage stage : plan.stages) {
            if (MACERATOR.equals(stage.recipe.machineId)) {
                sawMacerator = true;
                assertEquals(2, stage.consumedInputs.getOrDefault(ingot, 0));
            }
            if (ASSEMBLER.equals(stage.recipe.machineId)) sawAssembler = true;
        }
        assertTrue(sawMacerator && sawAssembler, "replayed stages: " + plan.stages);
    }

    @Test
    void partialRootStockIsDeductedAndReplayProducesOnlyTheShortfall() {
        ItemKey target = ItemKey.of("test:partial_target");
        ItemKey ingot = ItemKey.of("test:partial_ingot");
        craft("make-partial", target, 1, consumed(ingot, 2));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(target, 1);
        stock.put(ingot, 2);

        SimulationResult result = simulate(target, 2, stock, List.of());

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals(1, result.stockCovered);
        assertEquals(1, result.needed());
        assertEquals(1, result.witness.requiredCount, "witness root is the shortfall (replay-compatible)");
        assertEquals(2, result.witness.children.get(0).fromStockCount);

        ProductionPlan plan = replay(result, stock, List.of(), false);
        assertNotNull(plan);
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.stages.size());
        assertEquals(1, plan.stages.get(0).batches);
    }

    @Test
    void targetAlreadyCoveredByStockIsFeasibleWithoutSearchAndReplaysAsEmptyPlan() {
        ItemKey target = ItemKey.of("test:stock_only");
        ItemKey ingot = ItemKey.of("test:stock_only_ingot");
        craft("never-needed", target, 1, consumed(ingot, 1));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(target, 2);

        SimulationResult result = simulate(target, 2, stock, List.of());

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals(2, result.stockCovered);
        assertEquals(0, result.needed());
        assertNotNull(result.witness);
        assertNull(result.witness.recipe);
        assertEquals(2, result.witness.fromStockCount);
        assertEquals(0, result.stats.nodes);
        assertTrue(result.replayable());

        ProductionPlan plan = replay(result, stock, List.of(), false);
        assertNotNull(plan);
        assertTrue(plan.success, plan.summary);
        assertTrue(plan.stages.isEmpty());
        assertEquals(2, plan.rootTree.fromStockCount);
    }

    // ------------------------------------------------------------------
    // 2) voltage / station conditions
    // ------------------------------------------------------------------

    @Test
    void voltageTooLowIsSkippedAndRecordedThenFallsBackToAllowedRecipe() {
        ItemKey target = ItemKey.of("test:voltage_target");
        ItemKey ingot = ItemKey.of("test:voltage_ingot");
        machine("hv-only", ASSEMBLER, target, 1, 3, -1, 0, false, consumed(ingot, 1));
        machine("lv-alt", ASSEMBLER, target, 1, 1, -1, 0, false, consumed(ingot, 1));
        Map<ItemKey, Integer> stock = Map.of(ingot, 1);
        List<WorldStation> stations = List.of(hv(ASSEMBLER), lv(0, ASSEMBLER));
        FeasibilitySimulator.Options opts = options();
        opts.maxVoltageTier = 1;

        SimulationResult result = simulate(target, 1, stock, stations, opts);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals("lv-alt", result.witness.recipe.recipeId);
        Rejection voltage = rejection(result, Rejection.Reason.VOLTAGE_TOO_LOW);
        assertNotNull(voltage, "voltage rejection expected: " + result.rejections);
        assertEquals("hv-only", voltage.recipe.recipeId);
        assertEquals(3, voltage.recipe.minTier);

        // 抬高电压后，HV 配方变得可用（同一份库存/站点，仅设置不同 → 结果不同）。
        opts.maxVoltageTier = 3;
        SimulationResult allowed = simulate(target, 1, stock, stations, opts);
        assertEquals(Status.FEASIBLE, allowed.status, allowed.summary);
        assertEquals("hv-only", allowed.witness.recipe.recipeId);
    }

    @Test
    void recipeWithMinTierAboveVoltageOnlyIsInfeasibleWithVoltageRejection() {
        ItemKey target = ItemKey.of("test:voltage_only_target");
        ItemKey ingot = ItemKey.of("test:voltage_only_ingot");
        machine("hv-only", ASSEMBLER, target, 1, 3, -1, 0, false, consumed(ingot, 1));
        Map<ItemKey, Integer> stock = Map.of(ingot, 1);
        FeasibilitySimulator.Options opts = options();
        opts.maxVoltageTier = 2;

        SimulationResult result = simulate(target, 1, stock, List.of(hv(ASSEMBLER)), opts);

        assertEquals(Status.INFEASIBLE, result.status, result.summary);
        assertNull(result.witness);
        assertTrue(hasRejection(result, Rejection.Reason.VOLTAGE_TOO_LOW), "rejections: " + result.rejections);
        assertFalse(result.stats.truncated, "a filtered candidate is not a budget truncation");
        assertNotNull(result.partialTree);
        assertEquals(1, gapsOfKind(result, Gap.Kind.STATION).size());
    }

    @Test
    void stationTierTooLowFallsBackToCraftingRecipeAndRecordsReason() {
        ItemKey target = ItemKey.of("test:tier_target");
        ItemKey ingot = ItemKey.of("test:tier_ingot");
        machine("tier-high", CENTRIFUGE, target, 1, 3, -1, 0, false, consumed(ingot, 1));
        craft("tier-fallback", target, 1, consumed(ingot, 1));
        Map<ItemKey, Integer> stock = Map.of(ingot, 1);

        SimulationResult result = simulate(target, 1, stock, List.of(lv(0, CENTRIFUGE)));

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals("tier-fallback", result.witness.recipe.recipeId);
        assertTrue(hasRejection(result, Rejection.Reason.STATION_TIER_TOO_LOW), "rejections: " + result.rejections);
    }

    @Test
    void stationTierTooLowWithoutFallbackIsInfeasibleAndReportsStationGapNotMissingMaterial() {
        ItemKey target = ItemKey.of("test:tier_only_target");
        ItemKey ingot = ItemKey.of("test:tier_only_ingot");
        machine("tier-high", CENTRIFUGE, target, 1, 3, -1, 0, false, consumed(ingot, 1));
        Map<ItemKey, Integer> stock = Map.of(ingot, 1);

        SimulationResult result = simulate(target, 1, stock, List.of(lv(0, CENTRIFUGE)));

        assertEquals(Status.INFEASIBLE, result.status, result.summary);
        assertTrue(hasRejection(result, Rejection.Reason.STATION_TIER_TOO_LOW), "rejections: " + result.rejections);
        assertNotNull(result.partialTree);
        List<Gap> stationGaps = gapsOfKind(result, Gap.Kind.STATION);
        assertEquals(1, stationGaps.size(), "gaps: " + result.gaps);
        assertTrue(gapsOfKind(result, Gap.Kind.MISSING).isEmpty(), "material must not be blamed when stock is enough");
        assertEquals(1, stationGaps.get(0).missingCount);
    }

    @Test
    void heatAndCleanroomConditionsAreCheckedAndFallbackRecipeWins() {
        ItemKey heatTarget = ItemKey.of("test:heat_target");
        ItemKey cleanTarget = ItemKey.of("test:clean_target");
        ItemKey ingot = ItemKey.of("test:heat_ingot");
        machine("heat-ebf", EBF, heatTarget, 1, 3, -1, 2700, false, consumed(ingot, 1));
        craft("heat-fallback", heatTarget, 1, consumed(ingot, 1));
        machine("clean-ebf", EBF, cleanTarget, 1, 3, -1, 0, true, consumed(ingot, 1));
        craft("clean-fallback", cleanTarget, 1, consumed(ingot, 1));
        Map<ItemKey, Integer> stock = Map.of(ingot, 2);
        // 1800 K 且不在超净间：无法满足 2700 K，也无法满足超净间。
        List<WorldStation> stations = List.of(ebf(3, 1800, false));

        SimulationResult heat = simulate(heatTarget, 1, stock, stations);
        assertEquals(Status.FEASIBLE, heat.status, heat.summary);
        assertEquals("heat-fallback", heat.witness.recipe.recipeId);
        Rejection heatRej = rejection(heat, Rejection.Reason.HEAT_TOO_LOW);
        assertNotNull(heatRej, "rejections: " + heat.rejections);
        assertEquals("heat-ebf", heatRej.recipe.recipeId);

        SimulationResult clean = simulate(cleanTarget, 1, stock, stations);
        assertEquals(Status.FEASIBLE, clean.status, clean.summary);
        assertEquals("clean-fallback", clean.witness.recipe.recipeId);
        assertTrue(hasRejection(clean, Rejection.Reason.NO_CLEANROOM), "rejections: " + clean.rejections);
    }

    @Test
    void heatOnlyTargetIsInfeasibleWithStationGap() {
        ItemKey target = ItemKey.of("test:heat_only_target");
        ItemKey ingot = ItemKey.of("test:heat_only_ingot");
        machine("heat-ebf", EBF, target, 1, 3, -1, 2700, false, consumed(ingot, 1));

        SimulationResult result = simulate(target, 1, Map.of(ingot, 1), List.of(ebf(3, 1800, false)));

        assertEquals(Status.INFEASIBLE, result.status, result.summary);
        assertTrue(hasRejection(result, Rejection.Reason.HEAT_TOO_LOW), "rejections: " + result.rejections);
        assertEquals(1, gapsOfKind(result, Gap.Kind.STATION).size());
        assertTrue(gapsOfKind(result, Gap.Kind.MISSING).isEmpty());
    }

    @Test
    void circuitSlotAndUnderpoweredConditionsAreChecked() {
        ItemKey circuitTarget = ItemKey.of("test:circuit_target");
        ItemKey slotTarget = ItemKey.of("test:slot_target");
        ItemKey underTarget = ItemKey.of("test:under_target");
        ItemKey ingot = ItemKey.of("test:cond_ingot");
        ItemKey dust = ItemKey.of("test:cond_dust");

        machine("needs-circuit", CENTRIFUGE, circuitTarget, 1, 1, 24, 0, false, consumed(ingot, 1));
        machine("needs-two-inputs", MACERATOR, slotTarget, 1, 1, -1, 0, false,
                consumed(ingot, 1), consumed(dust, 1));
        machine("needs-power", BENDER, underTarget, 1, 1, -1, 0, false, consumed(ingot, 1));

        List<WorldStation> stations = List.of(
                singleBlock(CENTRIFUGE, "Bronze Steam Centrifuge", List.of("gt:steam_bronze")),
                singleBlock(MACERATOR, "LV One-Slot Macerator", List.of("gt:in_slots=1")),
                singleBlock(BENDER, "Underpowered LV Bender", List.of("gt:underpowered")));
        Map<ItemKey, Integer> stock = Map.of(ingot, 3, dust, 1);

        SimulationResult circuit = simulate(circuitTarget, 1, stock, stations);
        assertEquals(Status.INFEASIBLE, circuit.status, circuit.summary);
        Rejection noCircuit = rejection(circuit, Rejection.Reason.NO_CIRCUIT);
        assertNotNull(noCircuit, "rejections: " + circuit.rejections);
        assertEquals("needs-circuit", noCircuit.recipe.recipeId);
        assertEquals(24, noCircuit.recipe.requiredCircuit);
        assertEquals(1, gapsOfKind(circuit, Gap.Kind.STATION).size());

        SimulationResult slot = simulate(slotTarget, 1, stock, stations);
        assertEquals(Status.INFEASIBLE, slot.status, slot.summary);
        assertTrue(hasRejection(slot, Rejection.Reason.SLOT_LIMIT), "rejections: " + slot.rejections);
        assertEquals(1, gapsOfKind(slot, Gap.Kind.STATION).size());

        SimulationResult under = simulate(underTarget, 1, stock, stations);
        assertEquals(Status.INFEASIBLE, under.status, under.summary);
        assertTrue(hasRejection(under, Rejection.Reason.STATION_UNPOWERED), "rejections: " + under.rejections);
        assertEquals(1, gapsOfKind(under, Gap.Kind.STATION).size());
    }

    @Test
    void missingStationIsReportedAsStationMissingNotMissingMaterial() {
        ItemKey target = ItemKey.of("test:no_station_target");
        ItemKey ingot = ItemKey.of("test:no_station_ingot");
        machine("needs-assembler", ASSEMBLER, target, 1, 1, -1, 0, false, consumed(ingot, 1));

        SimulationResult result = simulate(target, 1, Map.of(ingot, 1), List.of(lv(0, MACERATOR)));

        assertEquals(Status.INFEASIBLE, result.status, result.summary);
        Rejection rej = rejection(result, Rejection.Reason.STATION_MISSING);
        assertNotNull(rej, "rejections: " + result.rejections);
        assertEquals("needs-assembler", rej.recipe.recipeId);
        assertEquals(1, gapsOfKind(result, Gap.Kind.STATION).size());
        assertTrue(gapsOfKind(result, Gap.Kind.MISSING).isEmpty());
    }

    // ------------------------------------------------------------------
    // 3) cycles / legal splitting
    // ------------------------------------------------------------------

    @Test
    void ingotToMoltenToNuggetToIngotCycleTerminatesWithCycleRejection() {
        ItemKey ingot = ItemKey.of("test:copper_ingot");
        ItemKey molten = ItemKey.fluid("molten.copper");
        ItemKey nugget = ItemKey.of("test:copper_nugget");
        machine("solidify-ingot", FLUID_SOLIDIFIER, ingot, 1, 1, -1, 0, false, consumed(molten, 144));
        machine("melt-nugget", FLUID_EXTRACTOR, molten, 144, 1, -1, 0, false, consumed(nugget, 1));
        craft("ingot-to-nuggets", nugget, 9, consumed(ingot, 1));
        List<WorldStation> stations = List.of(lv(0, FLUID_SOLIDIFIER), lv(1, FLUID_EXTRACTOR));

        SimulationResult result = simulate(ingot, 1, Map.of(), stations);

        assertEquals(Status.INFEASIBLE, result.status, result.summary);
        assertNull(result.witness);
        assertNotNull(result.partialTree);
        assertTrue(hasRejection(result, Rejection.Reason.CYCLE), "rejections: " + result.rejections);
        assertTrue(result.stats.nodes < 20, "cycle must terminate quickly; nodes=" + result.stats.nodes);
        assertFalse(result.stats.truncated, "a pure cycle is an exhausted INFEASIBLE, not UNKNOWN");
        assertTrue(gapsOfKind(result, Gap.Kind.GATHER).isEmpty());
    }

    @Test
    void forwardGatherableRouteWinsOverTheCycleAndCanReplayWithInjectedGaps() {
        ItemKey ingot = ItemKey.of("test:copper_ingot2");
        ItemKey molten = ItemKey.fluid("molten.copper");
        ItemKey nugget = ItemKey.of("test:copper_nugget2");
        ItemKey ore = ItemKey.of("test:copper_ore2");
        machine("solidify-ingot", FLUID_SOLIDIFIER, ingot, 1, 1, -1, 0, false, consumed(molten, 144));
        machine("melt-nugget", FLUID_EXTRACTOR, molten, 144, 1, -1, 0, false, consumed(nugget, 1));
        craft("ingot-to-nuggets", nugget, 9, consumed(ingot, 1));
        machine("smelt-ore", MACERATOR, ingot, 1, 1, -1, 0, false, consumed(ore, 1));
        List<WorldStation> stations = List.of(lv(0, FLUID_SOLIDIFIER), lv(1, FLUID_EXTRACTOR), lv(2, MACERATOR));
        FeasibilitySimulator.Options opts = options();
        opts.gatherProvider = provider(Map.of(ore, new Gather(Set.of(), 0)));

        SimulationResult result = simulate(ingot, 1, Map.of(), stations, opts);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertNotNull(result.witness);
        assertEquals("smelt-ore", result.witness.recipe.recipeId, "forward gatherable route must beat the cycle");
        assertFalse(result.replayable());
        assertTrue(result.hasGatherGaps());
        List<Gap> gather = gapsOfKind(result, Gap.Kind.GATHER);
        assertEquals(1, gather.size(), "gaps: " + result.gaps);
        assertEquals(ore, gather.get(0).item);
        assertEquals(1, gather.get(0).missingCount);

        // 严格 replay：缺口不在库存 → null；注入缺口后可 replay 成真实 stages。
        assertNull(replay(result, Map.of(), stations, false));
        ProductionPlan plan = replay(result, Map.of(), stations, true);
        assertNotNull(plan);
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.stages.size());
    }

    @Test
    void materialEquivalentAliasCycleIsRejectedInsteadOfPseudoUnlocking() {
        ItemKey gtIngot = new ItemKey("gregtech:gt.metaitem.01", 11035, "Copper Ingot", Set.of("ingotCopper"));
        ItemKey ic2Ingot = new ItemKey("IC2:itemIngot", 0, "Copper Ingot", Set.of("ingotCopper"));
        ItemKey dust = new ItemKey("test:copper_dust", 0, "Copper Dust", Set.of("dustCopper"));
        machine("gt-from-dust", MACERATOR, gtIngot, 1, 1, -1, 0, false, consumed(dust, 1));
        machine("dust-from-ic2", MACERATOR, dust, 1, 1, -1, 0, false, consumed(ic2Ingot, 1));
        craft("ic2-from-gt", ic2Ingot, 1, consumed(gtIngot, 1));
        List<WorldStation> stations = List.of(lv(0, MACERATOR));

        SimulationResult result = simulate(gtIngot, 1, Map.of(), stations);

        assertEquals(Status.INFEASIBLE, result.status, result.summary);
        assertTrue(hasRejection(result, Rejection.Reason.MATERIAL_CYCLE), "rejections: " + result.rejections);
        assertTrue(result.stats.nodes < 20, "alias cycle must terminate quickly; nodes=" + result.stats.nodes);
        assertFalse(result.stats.truncated);

        // 加入一条真正正向的可采集路线后必须选它，不能靠别名环“伪解锁”。
        ItemKey ore = ItemKey.of("test:copper_ore_alias");
        craft("gt-from-ore", gtIngot, 1, consumed(ore, 2));
        FeasibilitySimulator.Options opts = options();
        opts.gatherProvider = provider(Map.of(ore, new Gather(Set.of(), 0)));
        SimulationResult feasible = simulate(gtIngot, 1, Map.of(), stations, opts);
        assertEquals(Status.FEASIBLE, feasible.status, feasible.summary);
        assertEquals("gt-from-ore", feasible.witness.recipe.recipeId);
        assertEquals(2, gapsOfKind(feasible, Gap.Kind.GATHER).get(0).missingCount);
    }

    @Test
    void splittingAnIngotIntoNuggetsRemainsAValidForwardRoute() {
        ItemKey gear = ItemKey.of("test:gear_split");
        ItemKey nugget = ItemKey.of("test:iron_nugget");
        ItemKey ingot = ItemKey.of("test:iron_ingot");
        craft("assemble", gear, 1, consumed(nugget, 5));
        craft("split", nugget, 9, consumed(ingot, 1));
        FeasibilitySimulator.Options opts = options();
        opts.gatherProvider = provider(Map.of(ingot, new Gather(Set.of(), 0)));

        SimulationResult result = simulate(gear, 1, Map.of(), List.of(), opts);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertFalse(hasRejection(result, Rejection.Reason.CYCLE));
        assertFalse(hasRejection(result, Rejection.Reason.MATERIAL_CYCLE));
        assertEquals("assemble", result.witness.recipe.recipeId);
        RecipeTreeNode nuggetNode = result.witness.children.get(0);
        assertEquals(nugget, nuggetNode.item);
        assertEquals("split", nuggetNode.recipe.recipeId);
        assertEquals(5, nuggetNode.requiredCount);
        assertEquals(1, nuggetNode.children.size());
        RecipeTreeNode ingotNode = nuggetNode.children.get(0);
        assertEquals(ingot, ingotNode.item);
        assertNull(ingotNode.recipe, "the ingot is the gathered leaf below the split");
        assertTrue(ingotNode.missing);
        assertEquals(0, ingotNode.fromStockCount);
        assertEquals(1, ingotNode.requiredCount);
        assertEquals(1, gapsOfKind(result, Gap.Kind.GATHER).size());
        assertEquals(ingot, gapsOfKind(result, Gap.Kind.GATHER).get(0).item);

        // 严格 replay 失败（缺口不在库存）；注入缺口后拆粒路线应能 replay（2 个手工合成阶段）。
        assertNull(replay(result, Map.of(), List.of(), false));
        ProductionPlan plan = replay(result, Map.of(), List.of(), true);
        assertNotNull(plan, "split route should replay after injecting the gathered ingot");
        assertTrue(plan.success, plan.summary);
        assertEquals(2, plan.stages.size(), "expected nugget split + gear assembly: " + plan.stages);
    }

    // ------------------------------------------------------------------
    // 4) gatherable / dimension gate / ordering
    // ------------------------------------------------------------------

    @Test
    void t0LongChainBeatsT1SingleStepWhenT1IsNotGatherableInSelectedDimensions() {
        OrderingFixture f = orderingFixture();
        FeasibilitySimulator.Options opts = options();
        opts.accessibleDimensions = new LinkedHashSet<>(List.of("Overworld"));
        opts.gatherProvider = provider(Map.of(
                f.raw0, new Gather(Set.of("Overworld"), 0),
                f.raw1, new Gather(Set.of("Moon"), 1)));

        SimulationResult result = simulate(f.target, 1, Map.of(), List.of(), opts);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals("long-root", result.witness.recipe.recipeId,
                "T0 long chain must be chosen over a T1 single-step route using an unselected dimension");
        assertEquals("long-mid", result.witness.children.get(0).recipe.recipeId);
        List<Gap> gather = gapsOfKind(result, Gap.Kind.GATHER);
        assertEquals(1, gather.size(), "gaps: " + result.gaps);
        assertEquals(f.raw0, gather.get(0).item);
        assertEquals(0, gather.get(0).tier);
    }

    @Test
    void t0LongChainBeatsT1SingleStepEvenWhenBothDimensionsAreAccessible() {
        OrderingFixture f = orderingFixture();
        FeasibilitySimulator.Options opts = options();
        opts.accessibleDimensions = new LinkedHashSet<>(List.of("Overworld", "Moon"));
        opts.gatherProvider = provider(Map.of(
                f.raw0, new Gather(Set.of("Overworld"), 0),
                f.raw1, new Gather(Set.of("Moon"), 1)));

        SimulationResult result = simulate(f.target, 1, Map.of(), List.of(), opts);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals("long-root", result.witness.recipe.recipeId,
                "lower gather tier (T0) must win over shorter T1 route; materialDepth must not dominate");
        assertEquals(0, gapsOfKind(result, Gap.Kind.GATHER).get(0).tier);
    }

    @Test
    void stockedT1ResourceCountsAsTier0AndLetsTheSingleStepWin() {
        OrderingFixture f = orderingFixture();
        FeasibilitySimulator.Options opts = options();
        opts.accessibleDimensions = new LinkedHashSet<>(List.of("Overworld", "Moon"));
        opts.gatherProvider = provider(Map.of(
                f.raw0, new Gather(Set.of("Overworld"), 0),
                f.raw1, new Gather(Set.of("Moon"), 1)));

        SimulationResult result = simulate(f.target, 1, Map.of(f.raw1, 1), List.of(), opts);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals("short-t1", result.witness.recipe.recipeId,
                "stock already has the T1 material → treated as tier 0 and may beat the T0 chain");
        assertTrue(result.replayable());
        assertTrue(result.gaps.isEmpty());
    }

    @Test
    void partialStockOfT1LeavesTheRemainderAsT1SoTheT0ChainStillWins() {
        OrderingFixture f = orderingFixture();
        FeasibilitySimulator.Options opts = options();
        opts.accessibleDimensions = new LinkedHashSet<>(List.of("Overworld", "Moon"));
        opts.gatherProvider = provider(Map.of(
                f.raw0, new Gather(Set.of("Overworld"), 0),
                f.raw1, new Gather(Set.of("Moon"), 1)));

        // 目标 2 个：short-t1 每批 1 个、需 raw1×2；库存仅 1 个 raw1 → 余量仍算 T1，T0 长链应胜出。
        SimulationResult result = simulate(f.target, 2, Map.of(f.raw1, 1), List.of(), opts);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals("long-root", result.witness.recipe.recipeId,
                "insufficient T1 stock leaves a T1 remainder, so the T0 chain must win");
        assertEquals(2, result.witness.batches);
        List<Gap> gather = gapsOfKind(result, Gap.Kind.GATHER);
        assertEquals(1, gather.size(), "gaps: " + result.gaps);
        assertEquals(f.raw0, gather.get(0).item);
        assertEquals(4, gather.get(0).missingCount, "2 batches × mid(1) × raw0(2)");
    }

    @Test
    void whenOnlyT1DimensionIsAccessibleTheSingleStepIsChosenWithGatherGap() {
        OrderingFixture f = orderingFixture();
        FeasibilitySimulator.Options opts = options();
        opts.accessibleDimensions = new LinkedHashSet<>(List.of("Moon"));
        opts.gatherProvider = provider(Map.of(
                f.raw0, new Gather(Set.of("Overworld"), 0),
                f.raw1, new Gather(Set.of("Moon"), 1)));

        SimulationResult result = simulate(f.target, 1, Map.of(), List.of(), opts);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals("short-t1", result.witness.recipe.recipeId,
                "only the Moon route is accessible in the selected dimensions");
        List<Gap> gather = gapsOfKind(result, Gap.Kind.GATHER);
        assertEquals(1, gather.size(), "gaps: " + result.gaps);
        assertEquals(f.raw1, gather.get(0).item);
        assertEquals(1, gather.get(0).tier);
    }

    @Test
    void unselectedDimensionGatherableIsInfeasibleWithDimensionGapAndRejection() {
        ItemKey target = ItemKey.of("test:moon_target");
        ItemKey moonOre = ItemKey.of("test:moon_ore");
        craft("moon-only", target, 1, consumed(moonOre, 2));
        FeasibilitySimulator.Options opts = options();
        opts.accessibleDimensions = new LinkedHashSet<>(List.of("Overworld"));
        opts.gatherProvider = provider(Map.of(moonOre, new Gather(Set.of("Moon"), 1)));

        SimulationResult blocked = simulate(target, 1, Map.of(), List.of(), opts);

        assertEquals(Status.INFEASIBLE, blocked.status, blocked.summary);
        assertNull(blocked.witness);
        assertNotNull(blocked.partialTree);
        assertTrue(hasRejection(blocked, Rejection.Reason.INACCESSIBLE_DIMENSION), "rejections: " + blocked.rejections);
        List<Gap> dims = gapsOfKind(blocked, Gap.Kind.DIMENSION_UNAVAILABLE);
        assertEquals(1, dims.size(), "gaps: " + blocked.gaps);
        assertEquals(moonOre, dims.get(0).item);
        assertEquals(2, dims.get(0).missingCount);
        assertTrue(dims.get(0).detail.contains("Moon"), dims.get(0).detail);
        assertTrue(gapsOfKind(blocked, Gap.Kind.GATHER).isEmpty());

        // 勾上 Moon 后同一路线变为 FEASIBLE（需采集缺口）。
        opts.accessibleDimensions = new LinkedHashSet<>(List.of("Overworld", "Moon"));
        SimulationResult ok = simulate(target, 1, Map.of(), List.of(), opts);
        assertEquals(Status.FEASIBLE, ok.status, ok.summary);
        assertEquals(1, gapsOfKind(ok, Gap.Kind.GATHER).size());
        assertEquals(2, gapsOfKind(ok, Gap.Kind.GATHER).get(0).missingCount);
    }

    @Test
    void unobtainableLeafIsMissingGapAndRejectionNotGatherable() {
        ItemKey target = ItemKey.of("test:missing_target");
        ItemKey unobtainable = ItemKey.of("test:not_in_config");
        craft("needs-unobtainable", target, 1, consumed(unobtainable, 3));
        FeasibilitySimulator.Options opts = options();
        opts.gatherProvider = provider(Map.of());

        SimulationResult result = simulate(target, 1, Map.of(), List.of(), opts);

        assertEquals(Status.INFEASIBLE, result.status, result.summary);
        assertFalse(result.hasGatherGaps());
        assertTrue(hasRejection(result, Rejection.Reason.NO_RECIPE), "rejections: " + result.rejections);
        List<Gap> missing = gapsOfKind(result, Gap.Kind.MISSING);
        assertEquals(1, missing.size(), "gaps: " + result.gaps);
        assertEquals(unobtainable, missing.get(0).item);
        assertEquals(3, missing.get(0).missingCount);
        assertEquals(2, result.stats.nodes, "root + the unobtainable leaf");
    }

    @Test
    void unlimitedDimensionGatherableWorksEvenWhenNoDimensionsAreSelected() {
        ItemKey target = ItemKey.of("test:free_target");
        ItemKey crop = ItemKey.of("test:free_crop");
        craft("free-recipe", target, 1, consumed(crop, 2));
        FeasibilitySimulator.Options opts = options();
        opts.accessibleDimensions = new LinkedHashSet<>(); // 未勾选任何维度
        opts.gatherProvider = provider(Map.of(crop, new Gather(Set.of(), 0)));

        SimulationResult result = simulate(target, 1, Map.of(), List.of(), opts);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        List<Gap> gather = gapsOfKind(result, Gap.Kind.GATHER);
        assertEquals(1, gather.size(), "gaps: " + result.gaps);
        assertTrue(gather.get(0).detail.contains("不限维度"), gather.get(0).detail);
        assertTrue(gather.get(0).dimensions.isEmpty());
        assertEquals(2, gather.get(0).missingCount);
    }

    @Test
    void stockBackedRecipeBeatsGatheringTheSameItem() {
        ItemKey target = ItemKey.of("test:stock_vs_gather_target");
        ItemKey raw = ItemKey.of("test:stock_vs_gather_raw");
        ItemKey ingot = ItemKey.of("test:stock_vs_gather_ingot");
        craft("gather-route", target, 1, consumed(raw, 1));
        craft("stock-route", target, 1, consumed(ingot, 1));
        FeasibilitySimulator.Options opts = options();
        opts.accessibleDimensions = new LinkedHashSet<>(List.of("Overworld", "Moon"));
        opts.gatherProvider = provider(Map.of(raw, new Gather(Set.of("Moon"), 1)));

        SimulationResult result = simulate(target, 1, Map.of(ingot, 1), List.of(), opts);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals("stock-route", result.witness.recipe.recipeId,
                "a stock-backed route (tier 0, no gaps) must beat gathering");
        assertTrue(result.replayable());
        assertTrue(result.gaps.isEmpty());
    }

    private static final class OrderingFixture {
        ItemKey target = ItemKey.of("test:order_target");
        ItemKey mid = ItemKey.of("test:order_mid");
        ItemKey raw0 = ItemKey.of("test:order_ore_t0");
        ItemKey raw1 = ItemKey.of("test:order_ore_t1");
    }

    private OrderingFixture orderingFixture() {
        OrderingFixture f = new OrderingFixture();
        craft("short-t1", f.target, 1, consumed(f.raw1, 1));
        craft("long-mid", f.mid, 1, consumed(f.raw0, 2));
        craft("long-root", f.target, 1, consumed(f.mid, 1));
        return f;
    }

    // ------------------------------------------------------------------
    // 5) budgets / cancellation → UNKNOWN
    // ------------------------------------------------------------------

    private static final class BudgetFixture {
        ItemKey a1 = ItemKey.of("test:budget_a1");
        ItemKey a2 = ItemKey.of("test:budget_a2");
        ItemKey a3 = ItemKey.of("test:budget_a3");
        ItemKey raw = ItemKey.of("test:budget_raw");
    }

    private BudgetFixture budgetFixture() {
        BudgetFixture f = new BudgetFixture();
        craft("a1", f.a1, 1, consumed(f.a2, 1));
        craft("a2", f.a2, 1, consumed(f.a3, 1));
        craft("a3", f.a3, 1, consumed(f.raw, 1));
        return f;
    }

    @Test
    void tightNodeBudgetReturnsUnknownNotInfeasibleAndPartialTree() {
        BudgetFixture f = budgetFixture();
        FeasibilitySimulator.Options opts = options();
        opts.maxNodes = 1;

        SimulationResult result = simulate(f.a1, 1, Map.of(f.raw, 1), List.of(), opts);

        assertEquals(Status.UNKNOWN, result.status, result.summary);
        assertNull(result.witness);
        assertTrue(result.stats.truncated);
        assertEquals(Truncation.NODES, result.stats.truncation);
        assertTrue(hasRejection(result, Rejection.Reason.BUDGET_NODES), "rejections: " + result.rejections);
        assertNotNull(result.partialTree, "allowPartialTree should still expose the unfinished route");
        assertTrue(result.partialTree.hasUnverifiedBranch);
        assertFalse(result.replayable(), "UNKNOWN must never look like a replayable route");
        assertTrue(gapsOfKind(result, Gap.Kind.BUDGET).size() >= 1, "gaps: " + result.gaps);

        // 同一输入，预算充足 → FEASIBLE 且可 replay；证明上面只是截断而不是缺料。
        SimulationResult enough = simulate(f.a1, 1, Map.of(f.raw, 1), List.of(), options());
        assertEquals(Status.FEASIBLE, enough.status, enough.summary);
        ProductionPlan plan = replay(enough, Map.of(f.raw, 1), List.of(), false);
        assertNotNull(plan, "3-step chain with stocked raw should replay");
        assertTrue(plan.success, plan.summary);
        assertEquals(3, plan.stages.size(), "expected 3 crafting stages: " + plan.stages);
    }

    @Test
    void depthLimitReturnsUnknown() {
        BudgetFixture f = budgetFixture();
        FeasibilitySimulator.Options opts = options();
        opts.maxDepth = 1;

        SimulationResult result = simulate(f.a1, 1, Map.of(f.raw, 1), List.of(), opts);

        assertEquals(Status.UNKNOWN, result.status, result.summary);
        assertTrue(result.stats.truncated);
        assertEquals(Truncation.DEPTH, result.stats.truncation);
        assertTrue(hasRejection(result, Rejection.Reason.BUDGET_DEPTH), "rejections: " + result.rejections);
        assertNull(result.witness);
    }

    @Test
    void zeroTimeBudgetReturnsUnknownTime() {
        BudgetFixture f = budgetFixture();
        FeasibilitySimulator.Options opts = options();
        opts.maxTimeMs = 0L;

        SimulationResult result = simulate(f.a1, 1, Map.of(f.raw, 1), List.of(), opts);

        assertEquals(Status.UNKNOWN, result.status, result.summary);
        assertTrue(result.stats.truncated);
        assertEquals(Truncation.TIME, result.stats.truncation);
        assertTrue(hasRejection(result, Rejection.Reason.BUDGET_TIME), "rejections: " + result.rejections);
    }

    @Test
    void cancelledSearchReturnsUnknownAndNeverFeasible() {
        BudgetFixture f = budgetFixture();

        SimulationResult result = FeasibilitySimulator.simulate(f.a1, 1, Map.of(f.raw, 1), List.of(),
                source, options(), () -> true);

        assertEquals(Status.UNKNOWN, result.status, result.summary);
        assertTrue(result.stats.cancelled);
        assertTrue(result.stats.truncated);
        assertEquals(Truncation.CANCELLED, result.stats.truncation);
        assertNull(result.witness);
        assertNull(result.partialTree);
        assertTrue(hasRejection(result, Rejection.Reason.CANCELLED), "rejections: " + result.rejections);
    }

    @Test
    void candidateLimitTruncationReturnsUnknownWhileEnoughCandidatesAreInfeasible() {
        ItemKey target = ItemKey.of("test:cand_target");
        ItemKey missA = ItemKey.of("test:cand_miss_a");
        ItemKey missB = ItemKey.of("test:cand_miss_b");
        craft("cand-a", target, 1, consumed(missA, 1));
        craft("cand-b", target, 1, consumed(missB, 1));

        FeasibilitySimulator.Options tight = options();
        tight.maxCandidatesPerNode = 1;
        SimulationResult truncated = simulate(target, 1, Map.of(), List.of(), tight);
        assertEquals(Status.UNKNOWN, truncated.status, truncated.summary);
        assertTrue(truncated.stats.truncated);
        assertEquals(Truncation.CANDIDATES, truncated.stats.truncation);
        assertTrue(hasRejection(truncated, Rejection.Reason.BUDGET_CANDIDATES),
                "rejections: " + truncated.rejections);

        SimulationResult exhausted = simulate(target, 1, Map.of(), List.of(), options());
        assertEquals(Status.INFEASIBLE, exhausted.status, exhausted.summary);
        assertFalse(exhausted.stats.truncated);
        assertTrue(hasRejection(exhausted, Rejection.Reason.NO_RECIPE), "rejections: " + exhausted.rejections);
        List<Gap> missing = gapsOfKind(exhausted, Gap.Kind.MISSING);
        assertEquals(1, missing.size(), "best partial should carry one missing leaf: " + exhausted.gaps);
    }

    @Test
    void alternativeLimitTruncationReturnsUnknownWhileEnoughAlternativesAreInfeasible() {
        ItemKey target = ItemKey.of("test:alt_target");
        ItemKey missA = ItemKey.of("test:alt_miss_a");
        ItemKey missB = ItemKey.of("test:alt_miss_b");
        craft("alt-slot", target, 1,
                IngredientSpec.consumedAny(List.of(missA, missB), 1, "Either"));

        FeasibilitySimulator.Options tight = options();
        tight.maxAlternativesPerIngredient = 1;
        SimulationResult truncated = simulate(target, 1, Map.of(), List.of(), tight);
        assertEquals(Status.UNKNOWN, truncated.status, truncated.summary);
        assertTrue(truncated.stats.truncated);
        assertEquals(Truncation.ALTERNATIVES, truncated.stats.truncation);
        assertTrue(hasRejection(truncated, Rejection.Reason.BUDGET_ALTERNATIVES),
                "rejections: " + truncated.rejections);

        SimulationResult exhausted = simulate(target, 1, Map.of(), List.of(), options());
        assertEquals(Status.INFEASIBLE, exhausted.status, exhausted.summary);
        assertFalse(exhausted.stats.truncated);
    }

    // ------------------------------------------------------------------
    // 6) partial tree, gaps, alternatives, batches, extras, tools/circuit
    // ------------------------------------------------------------------

    @Test
    void partialTreeCarriesGapsAndWorksWithExistingMissingCollector() {
        ItemKey target = ItemKey.of("test:partial_gap_target");
        ItemKey a = ItemKey.of("test:partial_gap_a");
        ItemKey b = ItemKey.of("test:partial_gap_b");
        craft("two-inputs", target, 1, consumed(a, 1), consumed(b, 1));
        Map<ItemKey, Integer> stock = Map.of(a, 1);

        SimulationResult result = simulate(target, 1, stock, List.of());

        assertEquals(Status.INFEASIBLE, result.status, result.summary);
        assertNull(result.witness);
        assertNotNull(result.partialTree);
        List<Gap> missing = gapsOfKind(result, Gap.Kind.MISSING);
        assertEquals(1, missing.size(), "gaps: " + result.gaps);
        assertEquals(b, missing.get(0).item);
        assertEquals(1, missing.get(0).missingCount);
        assertTrue(result.gaps.stream().allMatch(g -> g.kind != Gap.Kind.GATHER));

        // partialTree 保留真实库存叶 + 缺失叶，现有缺口汇总可直接消费。
        RecipeTreeNode root = result.partialTree;
        assertTrue(root.missing);
        assertEquals(2, root.children.size());
        assertFalse(root.children.get(0).missing);
        assertEquals(1, root.children.get(0).fromStockCount);
        assertTrue(root.children.get(1).missing);
        List<ProductionPlan.MissingRequirement> reqs = ProductionPlanner.collectLeafMissingRequirements(root);
        assertEquals(1, reqs.size(), "missing: " + reqs);
        assertEquals(b, reqs.get(0).item);
        assertEquals(1, reqs.get(0).missingCount);

        // allowPartialTree=false → 不给残缺树（缺口/原因仍保留，供调用方解释 INFEASIBLE）。
        FeasibilitySimulator.Options opts = options();
        opts.allowPartialTree = false;
        SimulationResult noPartial = simulate(target, 1, stock, List.of(), opts);
        assertEquals(Status.INFEASIBLE, noPartial.status, noPartial.summary);
        assertNull(noPartial.partialTree);
        assertNull(noPartial.tree());
        assertEquals(1, gapsOfKind(noPartial, Gap.Kind.MISSING).size());
        assertEquals(b, gapsOfKind(noPartial, Gap.Kind.MISSING).get(0).item);
    }

    @Test
    void stockAcrossAlternativesSatisfiesASlotAndReplays() {
        ItemKey target = ItemKey.of("test:alt_stock_target");
        ItemKey a = ItemKey.of("test:alt_stock_a");
        ItemKey b = ItemKey.of("test:alt_stock_b");
        craft("alt-stock", target, 1, IngredientSpec.consumedAny(List.of(a, b), 2, "Either"));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(a, 1);
        stock.put(b, 1);

        SimulationResult result = simulate(target, 1, stock, List.of());

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertTrue(result.replayable());
        RecipeTreeNode slot = result.witness.children.get(0);
        assertEquals(2, slot.requiredCount);
        assertEquals(2, slot.fromStockCount);
        assertEquals(a, slot.item, "dominant concrete key (first taken) is exposed");
        assertTrue(a.matches(slot.item));

        ProductionPlan plan = replay(result, stock, List.of(), false);
        assertNotNull(plan, "mixed-alternative stock slot should still replay");
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.stages.size());
        assertEquals(1, plan.stages.get(0).consumedInputs.getOrDefault(a, 0));
        assertEquals(1, plan.stages.get(0).consumedInputs.getOrDefault(b, 0));
    }

    @Test
    void batchesRoundUpAndReplayMatchesTheWitnessBatches() {
        ItemKey target = ItemKey.of("test:batch_target");
        ItemKey ingot = ItemKey.of("test:batch_ingot");
        craft("batch-recipe", target, 3, consumed(ingot, 2));
        Map<ItemKey, Integer> stock = Map.of(ingot, 6);

        SimulationResult result = simulate(target, 8, stock, List.of());

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals(3, result.witness.batches, "ceil(8 / 3) = 3 batches");
        assertEquals(6, result.witness.children.get(0).fromStockCount, "3 batches × 2 ingots");
        assertTrue(result.replayable());

        ProductionPlan plan = replay(result, stock, List.of(), false);
        assertNotNull(plan);
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.stages.size());
        assertEquals(3, plan.stages.get(0).batches);
        assertEquals(6, plan.stages.get(0).consumedInputs.getOrDefault(ingot, 0));
    }

    @Test
    void extraOutputsAreCreditedAndCanFeedAnotherSlot() {
        ItemKey target = ItemKey.of("test:extra_target");
        ItemKey a = ItemKey.of("test:extra_a");
        ItemKey b = ItemKey.of("test:extra_b");
        ItemKey ingot = ItemKey.of("test:extra_ingot");
        craft("make-a", a, 2, consumed(ingot, 1));
        recipes.get(a).set(0, new RecipeStep("make-a", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(consumed(ingot, 1)), List.of(), false, a, 2,
                List.of(new RecipeStep.ItemAmount(b, 1))));
        craft("make-target", target, 1, consumed(a, 1), consumed(b, 1));
        Map<ItemKey, Integer> stock = Map.of(ingot, 1);

        SimulationResult result = simulate(target, 1, stock, List.of());

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals("make-target", result.witness.recipe.recipeId);
        RecipeTreeNode aNode = result.witness.children.get(0);
        RecipeTreeNode bNode = result.witness.children.get(1);
        assertEquals("make-a", aNode.recipe.recipeId);
        assertNull(bNode.recipe, "B comes from the byproduct of the A batch");
        assertEquals(1, bNode.fromStockCount);
        assertTrue(result.replayable(), "byproduct makes the route fully stock-backed");

        ProductionPlan plan = replay(result, stock, List.of(), false);
        assertNotNull(plan, "byproduct-credit route should replay");
        assertTrue(plan.success, plan.summary);
        assertEquals(2, plan.stages.size(), "expected A + target stages: " + plan.stages);
    }

    @Test
    void toolsAndProgrammedCircuitsArePlaceholdersInTheWitnessAndReplaySabotageFree() {
        ItemKey target = ItemKey.of("test:tool_target");
        ItemKey hammer = ItemKey.of("test:hammer");
        ItemKey ingot = ItemKey.of("test:tool_ingot");
        machine("tool-recipe", ASSEMBLER, target, 1, 1, 1, 0, false,
                IngredientSpec.circuit(1), IngredientSpec.tool(List.of(hammer), "Hammer"), consumed(ingot, 2));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(hammer, 1);
        stock.put(ingot, 2);
        List<WorldStation> stations = List.of(lv(0, ASSEMBLER));

        SimulationResult result = simulate(target, 1, stock, stations);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertEquals("tool-recipe", result.witness.recipe.recipeId);
        assertEquals(2, result.witness.children.size(),
                "children align with allocationOrder slots: nonConsumed placeholder + consumed input (circuit skipped)");
        RecipeTreeNode toolNode = result.witness.children.get(0);
        assertTrue(toolNode.catalyst);
        assertEquals(hammer, toolNode.item);
        assertEquals(1, toolNode.fromStockCount);
        RecipeTreeNode ingotNode = result.witness.children.get(1);
        assertEquals(ingot, ingotNode.item);
        assertEquals(2, ingotNode.fromStockCount);

        ProductionPlan plan = replay(result, stock, stations, false);
        assertNotNull(plan, "tool/circuit recipe should replay when the tool is in stock");
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.stages.size());
        assertTrue(plan.stages.get(0).requiredTools.contains(hammer), "tools: " + plan.stages.get(0).requiredTools);
        assertEquals(1, plan.stages.get(0).recipe.requiredCircuit);
    }

    @Test
    void partialStockPlusGatherFillTheSameSlotAndReplayAfterInjection() {
        ItemKey target = ItemKey.of("test:mixed_gather_target");
        ItemKey raw = ItemKey.of("test:mixed_gather_raw");
        craft("mixed-recipe", target, 1, consumed(raw, 2));
        Map<ItemKey, Integer> stock = Map.of(raw, 1);
        FeasibilitySimulator.Options opts = options();
        opts.gatherProvider = provider(Map.of(raw, new Gather(Set.of("Overworld"), 0)));

        SimulationResult result = simulate(target, 1, stock, List.of(), opts);

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        RecipeTreeNode slot = result.witness.children.get(0);
        assertEquals(raw, slot.item);
        assertEquals(2, slot.requiredCount);
        assertEquals(1, slot.fromStockCount, "1 of the 2 raw comes from stock");
        assertNull(slot.recipe);
        assertTrue(slot.missing, "the other 1 is a gather gap");
        assertTrue(slot.statusNote.contains("需采集"), slot.statusNote);
        List<Gap> gather = gapsOfKind(result, Gap.Kind.GATHER);
        assertEquals(1, gather.size(), "gaps: " + result.gaps);
        assertEquals(raw, gather.get(0).item);
        assertEquals(1, gather.get(0).missingCount);

        assertFalse(result.replayable());
        assertNull(replay(result, stock, List.of(), false), "1 raw is not enough for strict replay");
        ProductionPlan plan = replay(result, stock, List.of(), true);
        assertNotNull(plan, "injecting the 1 gathered raw should let the route replay");
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.stages.size());
        assertEquals(2, plan.stages.get(0).consumedInputs.getOrDefault(raw, 0));
    }

    @Test
    void partialStockPlusCraftedRemainderProducesAReplayableWitness() {
        ItemKey target = ItemKey.of("test:mixed_craft_target");
        ItemKey mid = ItemKey.of("test:mixed_craft_mid");
        ItemKey raw = ItemKey.of("test:mixed_craft_raw");
        craft("mixed-craft-root", target, 1, consumed(mid, 2));
        craft("mixed-craft-mid", mid, 1, consumed(raw, 1));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(mid, 1);
        stock.put(raw, 1);

        SimulationResult result = simulate(target, 1, stock, List.of());

        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertTrue(result.replayable(), "stock + crafted remainder uses only stock-backed leaves");
        RecipeTreeNode midNode = result.witness.children.get(0);
        assertEquals(mid, midNode.item);
        assertEquals("mixed-craft-mid", midNode.recipe.recipeId);
        assertEquals(2, midNode.requiredCount);
        assertEquals(1, midNode.fromStockCount, "1 mid already in stock");
        assertEquals(1, midNode.batches);
        assertEquals(1, midNode.craftedCount);

        ProductionPlan plan = replay(result, stock, List.of(), false);
        assertNotNull(plan, "stock + crafted remainder should replay");
        assertTrue(plan.success, plan.summary);
        assertEquals(2, plan.stages.size(), "expected mid + root stages: " + plan.stages);
    }

    @Test
    void missingToolIsFeasibleButNotReplayableAndRecordsToolUnverified() {
        ItemKey target = ItemKey.of("test:tool_missing_target");
        ItemKey hammer = ItemKey.of("test:tool_missing_hammer");
        ItemKey ingot = ItemKey.of("test:tool_missing_ingot");
        machine("tool-missing-recipe", ASSEMBLER, target, 1, 1, -1, 0, false,
                IngredientSpec.tool(List.of(hammer), "Hammer"), consumed(ingot, 1));
        Map<ItemKey, Integer> stock = Map.of(ingot, 1);
        List<WorldStation> stations = List.of(lv(0, ASSEMBLER));

        SimulationResult result = simulate(target, 1, stock, stations);

        // v1 不递归制作工具：见证存在（占位叶），但标记未核实 → 不可直接 replay。
        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertTrue(result.hasUnverifiedTools());
        assertEquals(1, result.stats.unverifiedToolSlots);
        assertFalse(result.replayable(), "missing tool must not be advertised as directly replayable");
        assertTrue(result.gaps.isEmpty());
        assertTrue(hasRejection(result, Rejection.Reason.TOOL_UNVERIFIED), "rejections: " + result.rejections);
        assertNull(replay(result, stock, stations, false),
                "replay is authoritative: it cannot run without the tool");
    }

    @Test
    void stockedAliasIngotIsChosenOverOtherAlternativesAndCanBeCraftedWhenOnlyAliasStockExists() {
        ItemKey gear = ItemKey.of("test:alias_gear");
        ItemKey gtIngot = new ItemKey("gregtech:gt.metaitem.01", 11035, "Copper Ingot", Set.of("ingotCopper"));
        ItemKey ic2Ingot = new ItemKey("IC2:itemIngot", 0, "Copper Ingot", Set.of("ingotCopper"));
        craft("gear-recipe", gear, 1, IngredientSpec.consumedAny(List.of(gtIngot, ic2Ingot), 4, "Copper Ingot"));

        Map<ItemKey, Integer> both = new LinkedHashMap<>();
        both.put(gtIngot, 4);
        both.put(ic2Ingot, 4);
        SimulationResult preferGt = simulate(gear, 1, both, List.of());
        assertEquals(Status.FEASIBLE, preferGt.status, preferGt.summary);
        assertEquals(gtIngot, preferGt.witness.children.get(0).item,
                "with both stocked, the original/GT alternative order is kept");
        assertEquals(4, preferGt.witness.children.get(0).fromStockCount);

        SimulationResult onlyIc2 = simulate(gear, 1, Map.of(ic2Ingot, 4), List.of());
        assertEquals(Status.FEASIBLE, onlyIc2.status, onlyIc2.summary);
        assertEquals(ic2Ingot, onlyIc2.witness.children.get(0).item,
                "when only the alias is stocked, the concrete stocked key is consumed");
        assertEquals(4, onlyIc2.witness.children.get(0).fromStockCount);

        ProductionPlan plan = replay(preferGt, both, List.of(), false);
        assertNotNull(plan, "alias stock route should replay");
        assertTrue(plan.success, plan.summary);
    }

    // ------------------------------------------------------------------
    // 7) GatherableResources adapter
    // ------------------------------------------------------------------

    @Test
    void gatherProviderAdapterFollowsGatherableResourcesSemantics() {
        ItemKey target = ItemKey.of("test:adapter_target");
        ItemKey moonOre = ItemKey.of("test:adapter_moon_ore");
        ItemKey crop = ItemKey.of("test:adapter_crop");
        craft("adapter-recipe", target, 1, consumed(moonOre, 1), consumed(crop, 2));

        String json = "{\"version\":1,\"schema\":\"gtnhrts:gatherable_resources\",\"entries\":["
                + "{\"itemKey\":\"" + moonOre.canonicalKey() + "\",\"name\":\"Moon Ore\",\"source\":\"ore_vein\","
                + "\"dimensions\":[\"Moon\"],\"tier\":1,\"enabled\":true,\"note\":\"\"},"
                + "{\"itemKey\":\"" + crop.canonicalKey() + "\",\"name\":\"Crop\",\"source\":\"crop\","
                + "\"dimensions\":[],\"tier\":null,\"enabled\":true,\"note\":\"\"},"
                + "{\"itemKey\":\"test:adapter_disabled\",\"name\":\"Disabled\",\"source\":\"other\","
                + "\"dimensions\":[\"Overworld\"],\"tier\":0,\"enabled\":false,\"note\":\"\"}"
                + "]}";
        GatherableResources resources = GatherableResources.parseJson(json);
        FeasibilitySimulator.GatherProvider adapter = FeasibilitySimulator.gatherProvider(resources);
        assertSame(FeasibilitySimulator.GatherProvider.NONE, FeasibilitySimulator.gatherProvider(null));
        assertNull(adapter.gatherDimensions(ItemKey.of("test:adapter_unknown")));
        assertNull(adapter.gatherDimensions(ItemKey.of("test:adapter_disabled")));
        assertEquals(Set.of(), adapter.gatherDimensions(crop));
        assertEquals(Set.of("Moon"), adapter.gatherDimensions(moonOre));
        assertEquals(1, adapter.gatherTier(moonOre));

        FeasibilitySimulator.Options overworldOnly = options();
        overworldOnly.gatherProvider = adapter;
        overworldOnly.accessibleDimensions = new LinkedHashSet<>(List.of("Overworld"));
        SimulationResult blocked = simulate(target, 1, Map.of(), List.of(), overworldOnly);
        assertEquals(Status.INFEASIBLE, blocked.status, blocked.summary);
        assertEquals(1, gapsOfKind(blocked, Gap.Kind.DIMENSION_UNAVAILABLE).size());
        assertEquals(0, gapsOfKind(blocked, Gap.Kind.MISSING).size(), "crop is unlimited-dimension → not missing");

        FeasibilitySimulator.Options withMoon = options();
        withMoon.gatherProvider = adapter;
        withMoon.accessibleDimensions = new LinkedHashSet<>(List.of("Overworld", "Moon"));
        SimulationResult feasible = simulate(target, 1, Map.of(), List.of(), withMoon);
        assertEquals(Status.FEASIBLE, feasible.status, feasible.summary);
        assertEquals(2, gapsOfKind(feasible, Gap.Kind.GATHER).size(), "gaps: " + feasible.gaps);
    }

    // ------------------------------------------------------------------
    // 候选截断 / probe 预算：库存路线（粗锡矿石 -> 锡锭 场景）不能被挤掉
    // ------------------------------------------------------------------

    @Test
    void stockBackedRecipeSurvivesCandidateTruncationAmongManyUnrelatedRecipes() {
        ItemKey target = ItemKey.of("test:tin_ingot");
        ItemKey rawOre = ItemKey.of("test:raw_tin_ore");
        for (int i = 0; i < 90; i++) {
            craft("junk-recipe-" + i, target, 1, consumed(ItemKey.of("test:junk_" + i), 1));
        }
        // 库存路线排在候选列表最后（模拟熔炉配方落在 100+ 候选尾部）。
        machine("smelt-raw-ore", MACERATOR, target, 1, 1, -1, 0, false, consumed(rawOre, 1));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(rawOre, 267);
        FeasibilitySimulator.Options opts = options();
        opts.maxCandidatesPerNode = 8; // 强制截断，只保留少量候选
        SimulationResult result = simulate(target, 1, stock, List.of(lv(0, MACERATOR)), opts);
        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertNotNull(result.witness, result.summary);
        assertEquals("smelt-raw-ore", result.witness.recipe.recipeId,
                "stock-backed recipe must be kept ahead of the candidate limit");
        assertTrue(result.replayable(), "stock-covered witness must be replayable: " + result.gaps);
        assertEquals(rawOre, result.witness.children.get(0).item);
        assertEquals(1, result.witness.children.get(0).fromStockCount);
    }

    @Test
    void exhaustedProbeBudgetStillPrefersStockBackedCandidate() {
        ItemKey target = ItemKey.of("test:probe_tin_ingot");
        ItemKey rawOre = ItemKey.of("test:probe_raw_ore");
        for (int i = 0; i < 20; i++) {
            craft("probe-junk-" + i, target, 1, consumed(ItemKey.of("test:probe_missing_" + i), 1));
        }
        machine("probe-smelt", MACERATOR, target, 1, 1, -1, 0, false, consumed(rawOre, 1));
        FeasibilitySimulator.Options opts = options();
        opts.maxProbeNodes = 1;
        opts.maxCandidatesPerNode = 8;
        SimulationResult result = simulate(target, 1, Map.of(rawOre, 3), List.of(lv(0, MACERATOR)), opts);
        assertEquals(Status.FEASIBLE, result.status, result.summary);
        assertNotNull(result.witness, result.summary);
        assertEquals("probe-smelt", result.witness.recipe.recipeId, result.summary);
        assertTrue(result.replayable(), "gaps: " + result.gaps);
    }
}
