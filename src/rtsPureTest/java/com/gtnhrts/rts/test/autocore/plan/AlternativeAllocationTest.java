package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.plan.core.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class AlternativeAllocationTest {

    @Test
    void fixedCaseTakesCopperFirstThenFlexibleCoreUsesTinAndFailureNamesWire() {
        ItemKey copper = PlanFixtures.item("copper");
        ItemKey tin = PlanFixtures.item("tin");
        ItemKey wireA = PlanFixtures.item("wire_a");
        ItemKey wireB = PlanFixtures.item("wire_b");
        ItemKey wireC = PlanFixtures.item("wire_c");
        ItemKey core = PlanFixtures.item("core");
        Recipe makeCore = PlanFixtures.recipe("r:core", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(copper, 1),
                        PlanFixtures.consumeAny(List.of(copper, tin), 1, 10_000, 0),
                        PlanFixtures.consumeAny(List.of(wireA, wireB, wireC), 1, 10_000, 0)),
                List.of(PlanFixtures.guaranteed(core, 1)));
        PlanCoreDraft draft = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(core, 1), PlanFixtures.stock(copper, 1, tin, 1),
                List.of(makeCore), List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.EXHAUSTED, draft.outcome());
        assertTrue(draft.stages().isEmpty());
        assertTrue(draft.failures().stream().anyMatch(f -> List.of(wireA, wireB, wireC)
                .contains(f.resource()) && f.required() == 1 && f.available() == 0));
        assertTrue(draft.failures().stream().noneMatch(f -> f.resource().equals(copper)
                || f.resource().equals(tin)));
    }

    @Test
    void quantumFourWithStockThreeReportsBlockedThenOneProducedUnitCompletesFour() {
        ItemKey copper = PlanFixtures.item("copper");
        ItemKey coal = PlanFixtures.item("coal");
        ItemKey product = PlanFixtures.item("quantum_product");
        Recipe consumeFour = PlanFixtures.recipe("r:quantum", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consumeAny(List.of(copper), 4, 10_000, 4)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        PlanCoreDraft missing = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(copper, 3),
                List.of(consumeFour), List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.EXHAUSTED, missing.outcome());
        FailureEvidence evidence = missing.failures().stream()
                .filter(f -> f.resource().equals(copper)).findFirst().orElseThrow();
        assertEquals(4, evidence.required());
        assertEquals(3, evidence.available());
        assertEquals(4, evidence.quantum());
        assertTrue(evidence.quantumBlocked());

        Recipe makeCopper = PlanFixtures.recipe("r:copper", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(coal, 1)),
                List.of(PlanFixtures.guaranteed(copper, 1)));
        PlanCoreDraft toppedUp = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(copper, 3, coal, 1),
                List.of(consumeFour, makeCopper), List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.READY, toppedUp.outcome());
        assertEquals(2, toppedUp.stages().size());
        assertEquals("r:copper", toppedUp.stages().get(0).recipeId().canonical());
        assertEquals("r:quantum", toppedUp.stages().get(1).recipeId().canonical());
        assertEquals(MapInt.of(copper, 4), MapInt.of(toppedUp.stages().get(1).consumed()));
        assertEquals(MapInt.of(copper, 3, coal, 1),
                MapInt.of(toppedUp.baseResourcesUsed()));
        assertEquals(1, toppedUp.edges().stream().filter(e -> e.kind() == EdgeKind.MATERIAL
                && e.fromStage() == 0 && e.toStage() == 1 && e.resource().equals(copper)
                && e.amount() == 1).count());
    }

    @Test
    void alternativesCanMixAcrossStockAndFluidButNeverFoldUnitsAndOrderIsDeterministic() {
        ItemKey copper = PlanFixtures.item("copper");
        ItemKey tin = PlanFixtures.item("tin");
        ItemKey product = PlanFixtures.item("mixed_product");
        Recipe solidMix = PlanFixtures.recipe("r:mixed", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consumeAny(List.of(tin, copper), 3, 10_000, 3)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        PlanRequest request = PlanFixtures.request(new Goal(product, 1),
                PlanFixtures.stock(copper, 2, tin, 1), List.of(solidMix),
                List.of(PlanFixtures.station("s1")));
        PlanCoreDraft first = new PlanCoreSolver().solve(request);
        PlanCoreDraft second = new PlanCoreSolver().solve(request);
        assertEquals(SearchOutcome.READY, first.outcome());
        assertEquals(first, second);
        assertEquals(MapInt.of(copper, 2, tin, 1), MapInt.of(first.stages().get(0).consumed()));
        assertEquals(MapInt.of(copper, 2, tin, 1), MapInt.of(first.baseResourcesUsed()));

        FluidKey water = PlanFixtures.fluid("water");
        Recipe liquidOrSolid = PlanFixtures.recipe("r:mixed_kind", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consumeEither(List.of(copper), List.of(water), 3)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        PlanCoreDraft mixed = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(water, 2, copper, 2),
                List.of(liquidOrSolid), List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.READY, mixed.outcome());
        assertEquals(MapInt.of(water, 2, copper, 1),
                MapInt.of(mixed.stages().get(0).consumed()));
        assertEquals(MapInt.of(water, 2, copper, 1), MapInt.of(mixed.baseResourcesUsed()));
    }

    private static final class MapInt {
        static String of(java.util.Map<ResourceKey, Integer> map) {
            java.util.TreeMap<String, Integer> sorted = new java.util.TreeMap<>();
            for (java.util.Map.Entry<ResourceKey, Integer> entry : map.entrySet()) {
                sorted.put(entry.getKey().canonical(), entry.getValue());
            }
            return sorted.toString();
        }

        static String of(Object... pairs) {
            java.util.TreeMap<String, Integer> sorted = new java.util.TreeMap<>();
            for (int i = 0; i < pairs.length; i += 2) {
                sorted.put(((ResourceKey) pairs[i]).canonical(), (Integer) pairs[i + 1]);
            }
            return sorted.toString();
        }
    }
}
