package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.machine.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.autocore.plan.batch.*;
import com.gtnhrts.rts.autocore.plan.core.BatchDecision;
import com.gtnhrts.rts.autocore.plan.core.BatchRequest;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BatchQuantumTest {

    @Test
    void explicitAndDerivedQuantumFollowTheFrozenTable() {
        Recipe explicitRecipe = BatchQuantumFixtures.recipe(RecipeKind.MACHINE,
                List.of(PlanFixtures.consumeAny(List.of(PlanFixtures.item("ore")), 8, 10_000, 2)),
                List.of(PlanFixtures.guaranteed(PlanFixtures.item("out"), 1)));
        QuantumResolution explicitResolution = BatchMath.effectiveQuantum(
                explicitRecipe, explicitRecipe.inputs().get(0));
        assertTrue(explicitResolution.valid());
        assertEquals(2, explicitResolution.quantum());
        assertEquals(QuantumResolution.QuantumKind.EXPLICIT, explicitResolution.kind());

        Recipe machine = BatchQuantumFixtures.recipe(RecipeKind.MACHINE,
                List.of(PlanFixtures.consumeAny(List.of(PlanFixtures.item("ore")), 3, 10_000, 0)),
                List.of(PlanFixtures.guaranteed(PlanFixtures.item("out"), 1)));
        assertEquals(new QuantumResolution(true, 3, QuantumResolution.QuantumKind.DERIVED_FIXED_SLOT,
                null), BatchMath.effectiveQuantum(machine, machine.inputs().get(0)));

        Recipe smelter = BatchQuantumFixtures.recipe(RecipeKind.SMELTERY,
                List.of(PlanFixtures.consumeAny(List.of(PlanFixtures.item("ore")), 4, 10_000, 0)),
                List.of(PlanFixtures.guaranteed(PlanFixtures.item("out"), 1)));
        assertEquals(4, BatchMath.effectiveQuantum(smelter, smelter.inputs().get(0)).quantum());

        Recipe fluid = BatchQuantumFixtures.recipe(RecipeKind.MACHINE,
                List.of(PlanFixtures.consumeAnyFluid(List.of(PlanFixtures.fluid("water")), 500)),
                List.of(PlanFixtures.guaranteed(PlanFixtures.item("out"), 1)));
        QuantumResolution fluidResolution = BatchMath.effectiveQuantum(fluid, fluid.inputs().get(0));
        assertEquals(1, fluidResolution.quantum());
        assertEquals(QuantumResolution.QuantumKind.DERIVED_FLUID, fluidResolution.kind());

        Recipe crafting = BatchQuantumFixtures.recipe(RecipeKind.CRAFTING,
                List.of(PlanFixtures.consumeAny(List.of(PlanFixtures.item("plank")), 1, 10_000, 0)),
                List.of(PlanFixtures.guaranteed(PlanFixtures.item("out"), 1)));
        QuantumResolution unit = BatchMath.effectiveQuantum(crafting, crafting.inputs().get(0));
        assertEquals(1, unit.quantum());
        assertEquals(QuantumResolution.QuantumKind.DERIVED_UNIT, unit.kind());

        Recipe toolRecipe = BatchQuantumFixtures.recipe(RecipeKind.MACHINE,
                List.of(PlanFixtures.tool(PlanFixtures.item("wrench"), 3)),
                List.of(PlanFixtures.guaranteed(PlanFixtures.item("out"), 1)));
        QuantumResolution ignored = BatchMath.effectiveQuantum(toolRecipe,
                toolRecipe.inputs().get(0));
        assertTrue(ignored.valid());
        assertEquals(0, ignored.quantum());
        assertEquals("not_consumed", ignored.reason());
    }

    @Test
    void invalidQuantumIsReportedOrRejectedBeforeBatchPlanner() {
        QuantumResolution tooLarge = BatchMath.resolveQuantum(RecipeKind.MACHINE, 8, 16, false, true);
        assertFalse(tooLarge.valid());
        assertEquals("quantum_invalid", tooLarge.reason());
        assertTrue(BatchMath.resolveQuantum(RecipeKind.MACHINE, 8, 5, false, true)
                .valid() == false);
        assertFalse(BatchMath.resolveQuantum(RecipeKind.CRAFTING, 0, 0, false, true).valid());

        // P050 Ingredient already enforces explicit quantum divisibility/count at construction.
        assertThrows(IllegalArgumentException.class,
                () -> PlanFixtures.consumeAny(List.of(PlanFixtures.item("ore")), 8, 10_000, 5));
        assertThrows(IllegalArgumentException.class,
                () -> PlanFixtures.consumeAny(List.of(PlanFixtures.item("ore")), 8, 10_000, -1));
        assertThrows(IllegalArgumentException.class, () -> BatchMath.effectiveQuantum(null,
                PlanFixtures.consume(PlanFixtures.item("ore"), 1)));
    }

    @Test
    void batchesCarrySurplusAndLimitsUseLongArithmetic() {
        BatchLimits limits = BatchLimits.standard();
        assertEquals(2, BatchMath.batchesFor(5, 4, limits));
        assertEquals(3, BatchMath.carry(5, 4));
        assertEquals(1, BatchMath.batchesFor(4, 4, limits));
        assertEquals(0, BatchMath.carry(4, 4));
        assertEquals(1, BatchMath.batchesFor(1, 4, limits));
        assertEquals(3, BatchMath.carry(1, 4));
        assertThrows(IllegalArgumentException.class, () -> BatchMath.batchesFor(0, 4, limits));
        assertThrows(IllegalArgumentException.class, () -> BatchMath.batchesFor(1, 0, limits));
        assertThrows(BatchMath.BatchLimitExceededException.class,
                () -> BatchMath.batchesFor(5000, 1, limits));
        assertEquals(0, BatchMath.carry(Integer.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class, () -> BatchMath.carry(Integer.MAX_VALUE,
                Integer.MAX_VALUE - 1));
    }

    @Test
    void noYieldIsInfeasibleAndDoesNotFabricateBatches() {
        var product = PlanFixtures.item("quantum_product");
        var raw = PlanFixtures.item("quantum_raw");
        Recipe recipe = BatchQuantumFixtures.recipe(RecipeKind.MACHINE,
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.chanced(product, 1, 5_000)));
        BatchDecision decision = new SlotBatchPlanner().decide(
                BatchQuantumFixtures.request(recipe, product, 1, 100, List.of(PlanFixtures.station("s1"))));
        assertFalse(decision.feasible());
        assertEquals("no_yield", decision.rejectReason());
        assertEquals("RTS-PLAN-002", decision.code());
        assertEquals(0, decision.batches());
        assertTrue(decision.shards().isEmpty());
        assertTrue(decision.perBatchConsumed().isEmpty());
        assertFalse(decision.diagnostics().isEmpty());
        assertEquals("rts.automation.plan.batch.diag.no_yield",
                decision.diagnostics().get(0).messageKey());
    }

    @Test
    void batchLimitSlotUnitLimitAndDeterminism() {
        var product = PlanFixtures.item("quantum_limit_product");
        var raw = PlanFixtures.item("quantum_limit_raw");
        Recipe recipe = BatchQuantumFixtures.recipe(RecipeKind.MACHINE,
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        var stations = List.of(PlanFixtures.station("s1"));

        BatchDecision tooMany = new SlotBatchPlanner(BatchLimits.standard()).decide(
                BatchQuantumFixtures.request(recipe, product, 5000, 100, stations));
        assertFalse(tooMany.feasible());
        assertEquals("limit_exceeded", tooMany.rejectReason());
        assertEquals("RTS-PLAN-016", tooMany.code());
        assertEquals(0, tooMany.batches());
        assertTrue(tooMany.guaranteedPerBatch().isEmpty());

        Recipe tooManySlots = BatchQuantumFixtures.recipe(RecipeKind.MACHINE,
                List.of(PlanFixtures.consume(PlanFixtures.item("a"), 1),
                        PlanFixtures.consume(PlanFixtures.item("b"), 1),
                        PlanFixtures.consume(PlanFixtures.item("c"), 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        BatchDecision slotLimit = new SlotBatchPlanner(new BatchLimits(100, 32, 2)).decide(
                BatchQuantumFixtures.request(tooManySlots, product, 1, 100, stations));
        assertFalse(slotLimit.feasible());
        assertEquals("slot_limit_exceeded", slotLimit.rejectReason());
        assertEquals("RTS-PLAN-002", slotLimit.code());

        BatchRequest validRequest = BatchQuantumFixtures.request(recipe, product, 5, 100, stations);
        BatchDecision first = new SlotBatchPlanner().decide(validRequest);
        BatchDecision second = new SlotBatchPlanner().decide(validRequest);
        assertTrue(first.feasible());
        assertEquals(5, first.batches());
        assertEquals(1, first.yieldPerBatch());
        assertEquals(0, first.surplus());
        assertEquals(first, second);
        assertEquals(Map.of(raw, 1), first.perBatchConsumed());
        assertTrue(first.chains().isEmpty());
        assertTrue(first.requiredPorts().isEmpty());
        for (PlanDiagnostic diagnostic : first.diagnostics()) {
            assertNotEquals("", diagnostic.messageKey());
        }
    }

}

final class BatchQuantumFixtures {

    private BatchQuantumFixtures() {
    }

    static Recipe recipe(RecipeKind kind, List<Ingredient> inputs, List<OutputSpec> outputs) {
        return new Recipe(RecipeId.parse("r:quantum_" + kind.name().toLowerCase()),
                "test", kind, PlanFixtures.goodGroup(), inputs, outputs,
                new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false),
                null, 1, Set.of());
    }

    static BatchRequest request(Recipe recipe, ResourceKey target, int need, int remainingBudget,
            List<Station> stations) {
        return BatchFixtures.request(recipe, target, need, remainingBudget, stations);
    }
}

final class BatchFixtures {

    private BatchFixtures() {
    }

    static BatchRequest request(Recipe recipe, ResourceKey target, int need, int remainingBudget,
            List<Station> stations) {
        return request(recipe, target, need, remainingBudget, stations,
                topology(List.of(), List.of()));
    }

    static BatchRequest request(Recipe recipe, ResourceKey target, int need, int remainingBudget,
            List<Station> stations, PortTopology topology) {
        Optional<StationId> preferred = stations.isEmpty() ? Optional.empty()
                : Optional.of(stations.get(0).id());
        return new BatchRequest(recipe, target, need, 0, preferred, stations, topology,
                PlanFixtures.policy(), remainingBudget);
    }

    static PortTopology topology(List<PortRef> ports, List<SharedPortGroup> groups) {
        Observation observation = new Observation(1L, 1L, "test",
                Confidence.OBSERVED);
        return new PortTopology("topo:test", 1L, ports, Map.of(), groups, observation);
    }

    static PortRef port(String id, PortKind kind, int capacity, Set<StationId> owners,
            String fluidFilter) {
        WorldPos pos = new WorldPos(0, new BlockPos(0, 64, 0));
        return new PortRef(new PortId(id), pos, kind, capacity, owners, Set.of(), Set.of(),
                fluidFilter);
    }

    static SharedPortGroup group(String id, Set<StationId> members, Set<PortId> inputs,
            Set<PortId> outputs, Set<PortId> energy) {
        return new SharedPortGroup(id, members, inputs, outputs, energy);
    }

    static StationId sid(String id) {
        return new StationId(id);
    }

    static PortId pid(String id) {
        return new PortId(id);
    }

    static Station station(String id, String group, int itemIn, int itemOut, int fluidIn,
            int fluidOut, int fluidInCap) {
        return stationCaps(id, group, itemIn, itemOut, fluidIn, fluidOut, fluidInCap, 1_000_000,
                itemIn, itemOut, fluidIn, fluidOut, fluidInCap);
    }

    static Station stationCaps(String id, String group, int specItemIn, int specItemOut,
            int specFluidIn, int specFluidOut, int specFluidInCap, int specFluidOutCap,
            int capItemIn, int capItemOut, int capFluidIn, int capFluidOut, int capFluidInCap) {
        Observation observation = new Observation(1L, 1L, "test", Confidence.OBSERVED);
        WorldPos pos = new WorldPos(0, new BlockPos(0, 64, 0));
        MachineSpec spec = new MachineSpec("machine:" + id, group,
                java.util.EnumSet.allOf(RecipeKind.class), 9, 100_000, true, true, specItemIn,
                specItemOut, specFluidIn, specFluidOut, specFluidInCap, specFluidOutCap);
        MachineCapability capability = new MachineCapability(2, 0, false, Set.of(1, 2),
                capItemIn, capItemOut, capFluidIn, capFluidOut, capFluidInCap, true, Set.of(group),
                Evidence.CONFIRMED);
        return new Station(new StationId(id), pos, spec, capability, TriState.YES, TriState.YES,
                false, Set.of(), observation);
    }

    static Recipe recipe(String id, List<Ingredient> inputs, List<OutputSpec> outputs) {
        return recipe(id, RecipeKind.MACHINE, 0, inputs, outputs);
    }

    static Recipe recipe(String id, RecipeKind kind, int minTier, List<Ingredient> inputs,
            List<OutputSpec> outputs) {
        return new Recipe(RecipeId.parse(id), "test", kind, PlanFixtures.goodGroup(), inputs,
                outputs, new RecipeConditions(minTier, 0, false, -1, List.of(), Set.of(), false,
                        false), null, 1, Set.of());
    }
}
