package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.machine.*;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.plan.batch.*;
import com.gtnhrts.rts.autocore.plan.core.BatchChain;
import com.gtnhrts.rts.autocore.plan.core.BatchDecision;
import com.gtnhrts.rts.autocore.plan.core.BatchRequest;
import com.gtnhrts.rts.autocore.plan.core.BatchShard;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SharedPortPlanningTest {

    private static final String G = PlanFixtures.goodGroup();

    @Test
    void adjacencyAloneNeverCreatesSharedPortsAndShardsRunInParallel() {
        ItemKey raw = PlanFixtures.item("adj_raw");
        ItemKey product = PlanFixtures.item("adj_product");
        Recipe recipe = itemRecipe("r:adj", raw, product);
        Station s1 = PlanFixtures.station("s1");
        Station s2 = PlanFixtures.station("s2");
        Set<StationId> owners = Set.of(s1.id(), s2.id());
        PortRef adjacent = BatchFixtures.port("p:adjacent", PortKind.ITEM_OUT, 8, owners, null);
        BatchRequest request = BatchFixtures.request(recipe, product, 2, 100, List.of(s1, s2),
                BatchFixtures.topology(List.of(adjacent), List.of()));
        BatchDecision decision = new SlotBatchPlanner().decide(request);
        assertTrue(decision.feasible());
        assertEquals(2, decision.shards().size());
        assertEquals(List.of(), decision.chains());
        assertTrue(decision.requiredPorts().isEmpty());
        assertFalse(decision.flags().contains(StageFlag.SHARED_PORT));
        SharedPortConstraint constraint = SharedPortPlanner.constrain(request, recipe,
                decision.batches(), decision.shards());
        assertTrue(constraint.feasible());
        assertTrue(constraint.requiredPorts().isEmpty());
        assertTrue(constraint.chains().isEmpty());
        assertEquals(0, constraint.capacity());
        assertEquals(0, constraint.demand());
        assertEquals(decision, new SlotBatchPlanner().decide(request));
    }

    @Test
    void sharedOutputSerializesAndCapacityIsSummedOncePerPhysicalPort() {
        ItemKey raw = PlanFixtures.item("out_raw");
        ItemKey product = PlanFixtures.item("out_product");
        Recipe recipe = itemRecipe("r:out", raw, product);
        Station s1 = PlanFixtures.station("s1");
        Station s2 = PlanFixtures.station("s2");
        Set<StationId> owners = Set.of(s1.id(), s2.id());
        PortId out = BatchFixtures.pid("p:shared_out");
        PortRef port = BatchFixtures.port(out.value(), PortKind.ITEM_OUT, 8, owners, null);
        SharedPortGroup group = BatchFixtures.group("g:out", owners, Set.of(), Set.of(out),
                Set.of());
        BatchRequest request = BatchFixtures.request(recipe, product, 2, 100, List.of(s1, s2),
                BatchFixtures.topology(List.of(port), List.of(group)));
        SharedPortConstraint constraint = SharedPortPlanner.constrain(request, recipe, 2,
                shards(2, 1, 1, s1, s2));
        assertTrue(constraint.feasible());
        assertEquals(Set.of(out), constraint.requiredPorts());
        assertEquals(List.of(new BatchChain(0, 1, true)), constraint.chains());
        assertEquals(8, constraint.capacity());
        assertEquals(2, constraint.demand());
        BatchDecision decision = new SlotBatchPlanner().decide(request);
        assertTrue(decision.feasible());
        assertEquals(Set.of(out), decision.requiredPorts());
        assertEquals(List.of(new BatchChain(0, 1, true)), decision.chains());
        assertTrue(decision.flags().contains(StageFlag.SHARED_PORT));

        PortRef tooSmall = BatchFixtures.port(out.value(), PortKind.ITEM_OUT, 1, owners, null);
        SharedPortConstraint rejected = SharedPortPlanner.constrain(
                BatchFixtures.request(recipe, product, 2, 100, List.of(s1, s2),
                        BatchFixtures.topology(List.of(tooSmall), List.of(group))),
                recipe, 2, shards(2, 1, 1, s1, s2));
        assertFalse(rejected.feasible());
        assertEquals("capacity", rejected.reason());
        assertEquals(1, rejected.capacity());
        assertEquals(2, rejected.demand());

        // P057 BatchDecision currently rejects code 015 in its constructor; P058 preserves the
        // authoritative 015 fact in diagnostics and falls back to decision.code()==null.
        BatchDecision infeasible = new SlotBatchPlanner().decide(
                BatchFixtures.request(recipe, product, 2, 100, List.of(s1, s2),
                        BatchFixtures.topology(List.of(tooSmall), List.of(group))));
        assertFalse(infeasible.feasible());
        assertEquals("capacity", infeasible.rejectReason());
        assertNull(infeasible.code());
        assertEquals(1, infeasible.diagnostics().size());
        assertEquals("RTS-PLAN-015", infeasible.diagnostics().get(0).code());
        assertEquals("rts.automation.plan.batch.diag.capacity",
                infeasible.diagnostics().get(0).messageKey());
        PlanDiagnostic typedCapacity = infeasible.diagnostics().get(0);
        assertEquals("capacity", typedCapacity.args().get("reason"));
        assertEquals("g:out", typedCapacity.args().get("groupId"));
        assertEquals("p:shared_out", typedCapacity.args().get("portId"));
        assertEquals("item_output", typedCapacity.args().get("section"));
        assertEquals(1, typedCapacity.args().get("capacity"));
        assertEquals(2, typedCapacity.args().get("demand"));
        assertEquals(product.canonical(), typedCapacity.args().get("resource"));
        assertEquals(0, typedCapacity.args().get("stageIndex"));
        assertTrue(infeasible.shards().isEmpty());
    }

    @Test
    void sharedInputMergesSameMaterialButSerializesHeterogeneousInputs() {
        ItemKey raw = PlanFixtures.item("in_raw");
        ItemKey ore = PlanFixtures.item("in_ore");
        ItemKey product = PlanFixtures.item("in_product");
        Station s1 = PlanFixtures.station("s1");
        Station s2 = PlanFixtures.station("s2");
        Set<StationId> owners = Set.of(s1.id(), s2.id());
        PortId in = BatchFixtures.pid("p:shared_in");
        PortRef port = BatchFixtures.port(in.value(), PortKind.ITEM_IN, 8, owners, null);
        SharedPortGroup group = BatchFixtures.group("g:in", owners, Set.of(in), Set.of(),
                Set.of());
        PortTopology topology = BatchFixtures.topology(List.of(port), List.of(group));

        Recipe oneMaterial = itemRecipe("r:in_one", raw, product);
        BatchRequest sameRequest = BatchFixtures.request(oneMaterial, product, 2, 100,
                List.of(s1, s2), topology);
        SharedPortConstraint same = SharedPortPlanner.constrain(sameRequest, oneMaterial, 2,
                shards(2, 1, 1, s1, s2));
        assertTrue(same.feasible());
        assertEquals(8, same.capacity());
        assertEquals(2, same.demand());
        assertEquals(Set.of(in), same.requiredPorts());
        assertTrue(same.chains().isEmpty());
        BatchDecision sameDecision = new SlotBatchPlanner().decide(sameRequest);
        assertTrue(sameDecision.feasible());
        assertTrue(sameDecision.chains().isEmpty());
        assertFalse(sameDecision.flags().contains(StageFlag.SHARED_PORT));

        Recipe twoMaterials = BatchFixtures.recipe("r:in_two",
                List.of(PlanFixtures.consume(raw, 1), PlanFixtures.consume(ore, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        BatchRequest heteroRequest = BatchFixtures.request(twoMaterials, product, 2, 100,
                List.of(s1, s2), topology);
        SharedPortConstraint hetero = SharedPortPlanner.constrain(heteroRequest, twoMaterials, 2,
                shards(2, 1, 1, s1, s2));
        assertTrue(hetero.feasible());
        assertEquals(4, hetero.demand());
        assertEquals(List.of(new BatchChain(0, 1, true)), hetero.chains());
        BatchDecision heteroDecision = new SlotBatchPlanner().decide(heteroRequest);
        assertTrue(heteroDecision.feasible());
        assertEquals(List.of(new BatchChain(0, 1, true)), heteroDecision.chains());
        assertTrue(heteroDecision.flags().contains(StageFlag.SHARED_PORT));
    }

    @Test
    void sharedEnergyComparesDistinctCapacityWithoutSerialChain() {
        ItemKey raw = PlanFixtures.item("energy_raw");
        ItemKey product = PlanFixtures.item("energy_product");
        Recipe recipe = BatchFixtures.recipe("r:energy", RecipeKind.MACHINE, 1,
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        Station s1 = PlanFixtures.station("s1");
        Station s2 = PlanFixtures.station("s2");
        Set<StationId> owners = Set.of(s1.id(), s2.id());
        PortId energy = BatchFixtures.pid("p:shared_energy");
        PortRef port = BatchFixtures.port(energy.value(), PortKind.ENERGY, 64, owners, null);
        SharedPortGroup group = BatchFixtures.group("g:energy", owners, Set.of(), Set.of(),
                Set.of(energy));
        PortTopology topology = BatchFixtures.topology(List.of(port), List.of(group));
        BatchRequest request = BatchFixtures.request(recipe, product, 2, 100, List.of(s1, s2),
                topology);
        SharedPortConstraint enough = SharedPortPlanner.constrain(request, recipe, 2,
                shards(2, 1, 1, s1, s2));
        assertTrue(enough.feasible());
        assertEquals(Set.of(energy), enough.requiredPorts());
        assertTrue(enough.chains().isEmpty());
        assertEquals(64, enough.capacity());
        assertEquals(64, enough.demand());
        BatchDecision decision = new SlotBatchPlanner().decide(request);
        assertTrue(decision.feasible());
        assertEquals(Set.of(energy), decision.requiredPorts());
        assertTrue(decision.chains().isEmpty());
        assertFalse(decision.flags().contains(StageFlag.SHARED_PORT));

        PortRef shortEnergy = BatchFixtures.port(energy.value(), PortKind.ENERGY, 63, owners,
                null);
        SharedPortConstraint refused = SharedPortPlanner.constrain(
                BatchFixtures.request(recipe, product, 2, 100, List.of(s1, s2),
                        BatchFixtures.topology(List.of(shortEnergy), List.of(group))),
                recipe, 2, shards(2, 1, 1, s1, s2));
        assertFalse(refused.feasible());
        assertEquals("capacity", refused.reason());
        assertEquals(63, refused.capacity());
        assertEquals(64, refused.demand());
    }

    @Test
    void fluidFiltersMustBePresentAndCompatibleWhileDistinctFluidsSerialize() {
        ItemKey product = PlanFixtures.item("fluid_shared_product");
        Recipe waterRecipe = BatchFixtures.recipe("r:fluid_water",
                List.of(PlanFixtures.consumeAnyFluid(List.of(PlanFixtures.fluid("water")), 100)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        Station s1 = PlanFixtures.station("s1");
        Station s2 = PlanFixtures.station("s2");
        Set<StationId> owners = Set.of(s1.id(), s2.id());
        PortId waterPort = BatchFixtures.pid("p:water_in");
        PortId lavaPort = BatchFixtures.pid("p:lava_in");
        PortRef waterRef = BatchFixtures.port(waterPort.value(), PortKind.FLUID_IN, 1_000,
                owners, "test:water");
        PortRef lavaRef = BatchFixtures.port(lavaPort.value(), PortKind.FLUID_IN, 1_000,
                owners, "test:lava");
        BatchRequest waterRequest = BatchFixtures.request(waterRecipe, product, 2, 100,
                List.of(s1, s2), BatchFixtures.topology(List.of(waterRef),
                        List.of(BatchFixtures.group("g:water", owners, Set.of(waterPort),
                                Set.of(), Set.of()))));
        SharedPortConstraint water = SharedPortPlanner.constrain(waterRequest, waterRecipe, 2,
                shards(2, 1, 1, s1, s2));
        assertTrue(water.feasible());
        assertEquals(Set.of(waterPort), water.requiredPorts());
        assertTrue(water.chains().isEmpty());
        assertEquals(200, water.demand());
        assertEquals(1_000, water.capacity());

        Recipe twoFluids = BatchFixtures.recipe("r:fluid_two",
                List.of(PlanFixtures.consumeAnyFluid(List.of(PlanFixtures.fluid("water")), 100),
                        PlanFixtures.consumeAnyFluid(List.of(PlanFixtures.fluid("lava")), 100)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        BatchRequest twoRequest = BatchFixtures.request(twoFluids, product, 2, 100,
                List.of(s1, s2), BatchFixtures.topology(List.of(waterRef, lavaRef),
                        List.of(BatchFixtures.group("g:two_fluids", owners,
                                Set.of(waterPort, lavaPort), Set.of(), Set.of()))));
        SharedPortConstraint hetero = SharedPortPlanner.constrain(twoRequest, twoFluids, 2,
                shards(2, 1, 1, s1, s2));
        assertTrue(hetero.feasible());
        assertEquals(Set.of(waterPort, lavaPort), hetero.requiredPorts());
        assertEquals(List.of(new BatchChain(0, 1, true)), hetero.chains());
        assertEquals(400, hetero.demand());
        assertEquals(2_000, hetero.capacity());

        // Recipe water cannot use a port explicitly filtered to lava.
        BatchRequest mismatch = BatchFixtures.request(waterRecipe, product, 2, 100,
                List.of(s1, s2), BatchFixtures.topology(List.of(lavaRef),
                        List.of(BatchFixtures.group("g:wrong_filter", owners, Set.of(lavaPort),
                                Set.of(), Set.of()))));
        SharedPortConstraint conflict = SharedPortPlanner.constrain(mismatch, waterRecipe, 2,
                shards(2, 1, 1, s1, s2));
        assertFalse(conflict.feasible());
        assertEquals("filter_conflict", conflict.reason());
        BatchDecision rejected = new SlotBatchPlanner().decide(mismatch);
        assertFalse(rejected.feasible());
        assertEquals("filter_conflict", rejected.rejectReason());
        assertTrue(rejected.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-015")));
    }

    @Test
    void invalidOwnersKindsPortsAndUnknownFiltersFailClosed() {
        ItemKey raw = PlanFixtures.item("invalid_raw");
        ItemKey product = PlanFixtures.item("invalid_product");
        Recipe recipe = itemRecipe("r:invalid", raw, product);
        Station s1 = PlanFixtures.station("s1");
        Station s2 = PlanFixtures.station("s2");
        Set<StationId> owners = Set.of(s1.id(), s2.id());
        List<BatchShard> shards = shards(2, 1, 1, s1, s2);
        PortId in = BatchFixtures.pid("p:invalid_in");
        PortId out = BatchFixtures.pid("p:invalid_out");
        PortId energy = BatchFixtures.pid("p:invalid_energy");
        PortId fluid = BatchFixtures.pid("p:invalid_fluid");

        assertReason("owner_mismatch", recipe, shards, owners, List.of(
                BatchFixtures.port(in.value(), PortKind.ITEM_IN, 8, Set.of(s1.id()), null)),
                List.of(BatchFixtures.group("g:in", owners, Set.of(in), Set.of(), Set.of())));
        assertReason("type_mismatch", recipe, shards, owners, List.of(
                BatchFixtures.port(out.value(), PortKind.ITEM_OUT, 8, owners, null)),
                List.of(BatchFixtures.group("g:in", owners, Set.of(out), Set.of(), Set.of())));
        assertReason("type_mismatch", recipe, shards, owners, List.of(
                BatchFixtures.port(energy.value(), PortKind.ENERGY, 64, owners, null)),
                List.of(BatchFixtures.group("g:in", owners, Set.of(energy), Set.of(), Set.of())));
        assertReason("unknown_port", recipe, shards, owners, List.of(),
                List.of(BatchFixtures.group("g:missing", owners, Set.of(in), Set.of(), Set.of())));
        PortRef inRef = BatchFixtures.port(in.value(), PortKind.ITEM_IN, 8, owners, null);
        assertReason("port_conflict", recipe, shards, owners, List.of(inRef),
                List.of(BatchFixtures.group("g:dup", owners, Set.of(in), Set.of(in), Set.of())));
        assertReason("port_conflict", recipe, shards, owners, List.of(inRef),
                List.of(BatchFixtures.group("g:dup", owners, Set.of(in), Set.of(), Set.of()),
                        BatchFixtures.group("g:dup", owners, Set.of(in), Set.of(), Set.of())));
        assertReason("unknown_filter", recipe, shards, owners, List.of(
                BatchFixtures.port(fluid.value(), PortKind.FLUID_IN, 1_000, owners, null)),
                List.of(BatchFixtures.group("g:fluid", owners, Set.of(fluid), Set.of(), Set.of())));
    }

    @Test
    void sharedConflictDecisionRetainsTyped015ContextAcrossReasons() {
        ItemKey raw = PlanFixtures.item("typed_raw");
        ItemKey product = PlanFixtures.item("typed_product");
        Recipe recipe = itemRecipe("r:typed", raw, product);
        Station s1 = PlanFixtures.station("s1");
        Station s2 = PlanFixtures.station("s2");
        Set<StationId> owners = Set.of(s1.id(), s2.id());
        PortId in = BatchFixtures.pid("p:typed_in");
        PortId fluid = BatchFixtures.pid("p:typed_fluid");
        List<Station> stations = List.of(s1, s2);

        BatchDecision ownerMismatch = new SlotBatchPlanner().decide(BatchFixtures.request(
                recipe, product, 2, 100, stations, BatchFixtures.topology(List.of(
                        BatchFixtures.port(in.value(), PortKind.ITEM_IN, 8, Set.of(s1.id()), null)),
                        List.of(BatchFixtures.group("g:typed_owner", owners, Set.of(in),
                                Set.of(), Set.of())))));
        assertTypedSharedFailure(ownerMismatch, "owner_mismatch", product);
        PlanDiagnostic ownerDiag = ownerMismatch.diagnostics().get(0);
        assertEquals("g:typed_owner", ownerDiag.args().get("groupId"));
        assertEquals("p:typed_in", ownerDiag.args().get("portId"));
        assertEquals("in", ownerDiag.args().get("section"));
        assertEquals("s1", ownerDiag.args().get("owner"));
        assertEquals("s1,s2", ownerDiag.args().get("members"));

        BatchDecision typeMismatch = new SlotBatchPlanner().decide(BatchFixtures.request(
                recipe, product, 2, 100, stations, BatchFixtures.topology(List.of(
                        BatchFixtures.port(in.value(), PortKind.ITEM_OUT, 8, owners, null)),
                        List.of(BatchFixtures.group("g:typed_type", owners, Set.of(in),
                                Set.of(), Set.of())))));
        assertTypedSharedFailure(typeMismatch, "type_mismatch", product);
        assertEquals("g:typed_type", typeMismatch.diagnostics().get(0).args().get("groupId"));
        assertEquals("p:typed_in", typeMismatch.diagnostics().get(0).args().get("portId"));

        BatchDecision unknownFilter = new SlotBatchPlanner().decide(BatchFixtures.request(
                recipe, product, 2, 100, stations, BatchFixtures.topology(List.of(
                        BatchFixtures.port(fluid.value(), PortKind.FLUID_IN, 1_000, owners, null)),
                        List.of(BatchFixtures.group("g:typed_filter", owners, Set.of(fluid),
                                Set.of(), Set.of())))));
        assertTypedSharedFailure(unknownFilter, "unknown_filter", product);
        PlanDiagnostic filterDiag = unknownFilter.diagnostics().get(0);
        assertEquals("g:typed_filter", filterDiag.args().get("groupId"));
        assertEquals("p:typed_fluid", filterDiag.args().get("portId"));
        assertEquals("in", filterDiag.args().get("section"));
    }

    private static void assertTypedSharedFailure(BatchDecision decision, String reason,
            ItemKey target) {
        assertFalse(decision.feasible());
        assertNull(decision.code());
        assertEquals(reason, decision.rejectReason());
        assertEquals(0, decision.batches());
        assertTrue(decision.shards().isEmpty());
        assertTrue(decision.chains().isEmpty());
        assertTrue(decision.requiredPorts().isEmpty());
        assertEquals(1, decision.diagnostics().size());
        PlanDiagnostic diagnostic = decision.diagnostics().get(0);
        assertEquals("RTS-PLAN-015", diagnostic.code());
        assertEquals("rts.automation.plan.batch.diag." + reason, diagnostic.messageKey());
        assertEquals(reason, diagnostic.args().get("reason"));
        assertEquals(target.canonical(), diagnostic.args().get("resource"));
        assertEquals(0, diagnostic.args().get("stageIndex"));
    }

    private static void assertReason(String expected, Recipe recipe, List<BatchShard> shards,
            Set<StationId> owners, List<PortRef> ports, List<SharedPortGroup> groups) {
        PortTopology topology = BatchFixtures.topology(ports, groups);
        List<Station> stations = List.of(PlanFixtures.station("s1"),
                PlanFixtures.station("s2"));
        BatchRequest request = BatchFixtures.request(recipe, PlanFixtures.item("invalid_product"),
                2, 100, stations, topology);
        SharedPortConstraint constraint = SharedPortPlanner.constrain(request, recipe, 2, shards);
        assertFalse(constraint.feasible(), expected);
        assertEquals(expected, constraint.reason());
    }

    private static Recipe itemRecipe(String id, ItemKey raw, ItemKey product) {
        return BatchFixtures.recipe(id, List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
    }

    private static List<BatchShard> shards(int count, int firstBatches, int restBatches,
            Station... stations) {
        java.util.ArrayList<BatchShard> result = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++) {
            result.add(new BatchShard(i, i == 0 ? firstBatches : restBatches,
                    stations[i].id(), 0));
        }
        return result;
    }
}
