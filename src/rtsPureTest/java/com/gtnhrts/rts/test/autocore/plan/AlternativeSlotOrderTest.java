package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.recipe.direction.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class AlternativeSlotOrderTest {
    private static ItemKey item(String name) { return RecycleDirectionTest.Fixtures.item(name); }
    private static FluidKey fluid(String name) { return RecycleDirectionTest.Fixtures.fluid(name); }

    @Test
    void boundary11CoreCaseWireSlotsPutFixedBeforeFlexibleAndMissingWireDoesNotBlameCopper() {
        ItemKey copper = item("test:copper");
        ItemKey tin = item("test:tin");
        ItemKey wire = item("test:wire");
        ItemKey product = item("test:product");
        Recipe recipe = RecycleDirectionTest.Fixtures.recipe("test:core_case", List.of(
                RecycleDirectionTest.Fixtures.consume(List.of(copper, tin)), // CORE flexible
                RecycleDirectionTest.Fixtures.consume(List.of(copper)),      // CASE fixed
                RecycleDirectionTest.Fixtures.consume(List.of(wire))),      // WIRE fixed, missing
                List.of(RecycleDirectionTest.Fixtures.primary(product)), Set.of());
        LinkedHashMap<ResourceKey, Integer> available = new LinkedHashMap<>();
        available.put(copper, 1);
        available.put(tin, 1);
        List<SlotView> slots = AlternativeSlotOrder.slots(recipe, available);
        assertEquals(List.of(2, 1, 0), slots.stream().map(SlotView::ingredientIndex).toList());
        SlotView wireSlot = slots.get(0);
        SlotView caseSlot = slots.get(1);
        SlotView coreSlot = slots.get(2);
        assertEquals(1, wireSlot.alternativeCount());
        assertEquals(0, wireSlot.availableTotal());
        assertEquals(List.of(wire), wireSlot.candidates());
        assertEquals(1, caseSlot.alternativeCount());
        assertEquals(1, caseSlot.availableTotal());
        assertEquals(List.of(copper), caseSlot.candidates());
        assertEquals(2, coreSlot.alternativeCount());
        assertEquals(2, coreSlot.availableTotal());
        assertEquals(List.of(copper, tin), coreSlot.candidates());
        // P057 allocates CASE first using copper. With the remaining copper=0,tin=1, CORE prefers tin.
        Map<ResourceKey, Integer> afterCase = new LinkedHashMap<>();
        afterCase.put(copper, 0);
        afterCase.put(tin, 1);
        assertEquals(List.of(tin, copper), AlternativeSlotOrder.candidates(coreSlot, afterCase));
        assertEquals(List.of(tin, copper),
                AlternativeSlotOrder.candidates(coreSlot, Map.of(tin, 1, copper, 0)));
        // With equal stock candidates fall back to canonical order and never drop zero-stock variants.
        assertEquals(List.of(copper, tin), AlternativeSlotOrder.candidates(coreSlot, available));
        assertEquals(List.of(wire), AlternativeSlotOrder.candidates(wireSlot, afterCase));
        // Inputs and caller maps are never modified by ordering helpers.
        assertEquals(List.of(List.of(copper, tin), List.of(copper), List.of(wire)),
                recipe.inputs().stream().map(Ingredient::anyOfItems).toList());
        assertEquals(Map.of(copper, 1, tin, 1), available);
    }

    @Test
    void candidatesDeduplicateWithinKindButNeverMergeItemAndFluidOrConvertUnits() {
        ItemKey itemA = item("test:a");
        ItemKey itemB = item("test:b");
        ItemKey itemSame = new ItemKey("same:thing", 0, "");
        FluidKey water = fluid("test:water");
        FluidKey oil = fluid("test:oil");
        FluidKey fluidSame = new FluidKey("same:thing", "");
        Ingredient mixed = RecycleDirectionTest.Fixtures.consumeBoth(
                List.of(itemB, itemA, itemA, itemSame), List.of(water, oil, water, fluidSame), 1);
        Recipe recipe = RecycleDirectionTest.Fixtures.recipe("test:mixed",
                List.of(mixed), List.of(RecycleDirectionTest.Fixtures.primary(item("test:out"))), Set.of());
        Map<ResourceKey, Integer> available = Map.of(itemA, 2, itemB, 2, itemSame, 1,
                water, 3, oil, 0, fluidSame, 1);
        List<SlotView> slots = AlternativeSlotOrder.slots(recipe, available);
        assertEquals(1, slots.size());
        SlotView slot = slots.get(0);
        assertEquals(6, slot.alternativeCount());
        assertEquals(6, slot.candidates().size());
        assertEquals(9, slot.availableTotal());
        assertTrue(slot.candidates().contains(itemA));
        assertTrue(slot.candidates().contains(itemB));
        assertTrue(slot.candidates().contains(itemSame));
        assertTrue(slot.candidates().contains(fluidSame));
        assertEquals(6, slot.candidates().stream().map(ResourceKey::canonical).distinct().count());
        List<ResourceKey> expectedCanonical = new ArrayList<>(slot.candidates());
        expectedCanonical.sort(Comparator.comparing(ResourceKey::canonical).thenComparing(k -> k.kind().name()));
        assertEquals(expectedCanonical, slot.candidates());
        List<ResourceKey> ordered = AlternativeSlotOrder.candidates(slot, available);
        assertEquals(6, ordered.size());
        assertEquals(water, ordered.get(0));
        assertEquals(oil, ordered.get(5));
        List<ResourceKey> expectedOrder = new ArrayList<>(slot.candidates());
        expectedOrder.sort(Comparator.comparingInt((ResourceKey k) -> available.getOrDefault(k, 0)).reversed()
                .thenComparing(ResourceKey::canonical).thenComparing(k -> k.kind().name()));
        assertEquals(expectedOrder, ordered);
    }

    @Test
    void slotOrderUsesAlternativeCountThenAvailableTotalThenSignatureThenIngredientIndex() {
        ItemKey a = item("test:a");
        ItemKey b = item("test:b");
        ItemKey c = item("test:c");
        ItemKey y = item("test:y");
        ItemKey z = item("test:z");
        ItemKey d = item("test:d");
        ItemKey e = item("test:e");
        ItemKey f = item("test:f");
        Recipe recipe = RecycleDirectionTest.Fixtures.recipe("test:slots", List.of(
                RecycleDirectionTest.Fixtures.consume(List.of(a, b, c)),  // 0 flexible3 total1
                RecycleDirectionTest.Fixtures.consume(List.of(z)),       // 1 fixed total5
                RecycleDirectionTest.Fixtures.consume(List.of(d, e, f)), // 2 flexible3 total0
                RecycleDirectionTest.Fixtures.consume(List.of(y)),       // 3 fixed total0
                RecycleDirectionTest.Fixtures.consume(List.of(a, b)),    // 4 flexible2 total0 sig a|b
                RecycleDirectionTest.Fixtures.consume(List.of(a, c))),   // 5 flexible2 total0 sig a|c
                List.of(RecycleDirectionTest.Fixtures.primary(item("test:out"))), Set.of());
        Map<ResourceKey, Integer> available = Map.of(a, 1, z, 5, y, 0);
        List<SlotView> slots = AlternativeSlotOrder.slots(recipe, available);
        assertEquals(List.of(3, 1, 4, 5, 2, 0),
                slots.stream().map(SlotView::ingredientIndex).toList());
        assertEquals(List.of(1, 1, 2, 2, 3, 3),
                slots.stream().map(SlotView::alternativeCount).toList());
        assertEquals(List.of(0, 5, 1, 1, 0, 1),
                slots.stream().map(SlotView::availableTotal).toList());
        assertEquals(List.of(a, b), slots.get(2).candidates());
        assertEquals(List.of(a, c), slots.get(3).candidates());
        // Equal available amounts order by canonical candidate; missing amount behaves as zero.
        assertEquals(List.of(a, b, c), AlternativeSlotOrder.candidates(slots.get(5), available));
        assertEquals(List.of(d, e, f), AlternativeSlotOrder.candidates(slots.get(4), available));
    }

    @Test
    void inputAlternativeIterationOrderAndMapIterationOrderDoNotChangeResult() {
        ItemKey a = item("test:a");
        ItemKey b = item("test:b");
        FluidKey water = fluid("test:water");
        Recipe recipe1 = RecycleDirectionTest.Fixtures.recipe("test:order",
                List.of(RecycleDirectionTest.Fixtures.consumeBoth(List.of(b, a, b), List.of(water), 1)),
                List.of(RecycleDirectionTest.Fixtures.primary(item("test:out"))), Set.of());
        Recipe recipe2 = RecycleDirectionTest.Fixtures.recipe("test:order",
                List.of(RecycleDirectionTest.Fixtures.consumeBoth(List.of(a, b), List.of(water, water), 1)),
                List.of(RecycleDirectionTest.Fixtures.primary(item("test:out"))), Set.of());
        Map<ResourceKey, Integer> map1 = new LinkedHashMap<>();
        map1.put(a, 1);
        map1.put(b, 2);
        map1.put(water, 3);
        Map<ResourceKey, Integer> map2 = new LinkedHashMap<>();
        map2.put(water, 3);
        map2.put(b, 2);
        map2.put(a, 1);
        List<SlotView> slots1 = AlternativeSlotOrder.slots(recipe1, map1);
        List<SlotView> slots2 = AlternativeSlotOrder.slots(recipe2, map2);
        assertEquals(slots1, slots2);
        assertEquals(AlternativeSlotOrder.candidates(slots1.get(0), map1),
                AlternativeSlotOrder.candidates(slots2.get(0), map2));
        // Direction evaluation equality is independent of recipe input list order and map iteration order.
        ItemKey target = item("test:target");
        ItemKey input = item("test:input");
        Recipe r1 = RecycleDirectionTest.Fixtures.forward("test:r1", input, target);
        Recipe r2 = RecycleDirectionTest.Fixtures.forward("test:r2", input, target);
        PlanPolicy policy = RecycleDirectionTest.Fixtures.policy(false, false);
        DirectionDecision d1 = FixturesEval.eval(List.of(r2, r1), map1, map2, target, policy);
        DirectionDecision d2 = FixturesEval.eval(List.of(r1, r2), map2, map1, target, policy);
        assertEquals(d1, d2);
    }

    private static final class FixturesEval {
        static DirectionDecision eval(List<Recipe> recipes, Map<ResourceKey, Integer> available1,
                Map<ResourceKey, Integer> available2, ItemKey target, PlanPolicy policy) {
            DirectionContext context = RecycleDirectionTest.Fixtures.context(
                    target, policy, available1, Set.of());
            DirectionDecision first = RecycleDirectionTest.Fixtures.evaluate(recipes, context);
            DirectionContext context2 = RecycleDirectionTest.Fixtures.context(
                    target, policy, available2, Set.of());
            DirectionDecision second = RecycleDirectionTest.Fixtures.evaluate(recipes, context2);
            assertEquals(first, second);
            return first;
        }
    }

    @Test
    void boundary12NullAndMalformedProgrammingInputsThrowIllegalArgumentException() {
        ItemKey target = item("test:target");
        ItemKey input = item("test:input");
        Recipe recipe = RecycleDirectionTest.Fixtures.forward("test:recipe", input, target);
        RecipeCatalog catalog = RecycleDirectionTest.Fixtures.catalog(recipe);
        PlanPolicy policy = RecycleDirectionTest.Fixtures.policy(false, false);
        DirectionContext ctx = RecycleDirectionTest.Fixtures.context(target, policy);
        assertThrows(IllegalArgumentException.class, () -> DirectionFilter.evaluate(null, ctx));
        assertThrows(IllegalArgumentException.class, () -> DirectionFilter.evaluate(catalog, null));
        assertThrows(IllegalArgumentException.class, () -> AlternativeSlotOrder.slots(null, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> AlternativeSlotOrder.slots(recipe, null));
        SlotView slot = new SlotView(0, List.of(input), 1, 0);
        assertThrows(IllegalArgumentException.class, () -> AlternativeSlotOrder.candidates(null, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> AlternativeSlotOrder.candidates(slot, null));
        assertThrows(IllegalArgumentException.class, () -> new SlotView(-1, List.of(input), 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new SlotView(0, List.of(), 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new SlotView(0, List.of(input), 2, 0));
        assertThrows(IllegalArgumentException.class, () -> new SlotView(0, List.of(input), 1, -1));
        assertThrows(IllegalArgumentException.class, () -> new SlotView(0, null, 1, 0));
        List<ResourceKey> withNullKey = new ArrayList<>();
        withNullKey.add(null);
        assertThrows(IllegalArgumentException.class, () -> new SlotView(0, withNullKey, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new RouteOption(null, DirectionKind.FORWARD, false, false));
        assertThrows(IllegalArgumentException.class, () -> new RouteOption(recipe, null, false, false));
        assertThrows(IllegalArgumentException.class, () -> new RouteRejection(null, RouteRejectionReason.SELF_LOOP));
        assertThrows(IllegalArgumentException.class, () -> new RouteRejection(recipe.id(), null));
        assertThrows(IllegalArgumentException.class, () -> new DirectionDecision(null, List.of(), List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new DirectionDecision(target, null, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new DirectionDecision(target, List.of(), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new DirectionDecision(target, List.of(), List.of(), null));
        assertThrows(IllegalArgumentException.class, () -> new DirectionContext(null, new Goal(target, 1),
                policy, Map.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new DirectionContext(target, null,
                policy, Map.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new DirectionContext(target, new Goal(target, 1),
                null, Map.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new DirectionContext(target, new Goal(target, 1),
                policy, null, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new DirectionContext(target, new Goal(target, 1),
                policy, Map.of(), null));
        ItemKey other = item("test:other");
        assertThrows(IllegalArgumentException.class, () -> new DirectionContext(target, new Goal(other, 1),
                policy, Map.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new DirectionContext(target, new Goal(target, 1),
                policy, Map.of(target, -1), Set.of()));
        Map<ResourceKey, Integer> nullValue = new HashMap<>();
        nullValue.put(target, null);
        assertThrows(IllegalArgumentException.class, () -> new DirectionContext(target, new Goal(target, 1),
                policy, nullValue, Set.of()));
        Set<ResourceKey> nullReserved = new HashSet<>();
        nullReserved.add(null);
        assertThrows(IllegalArgumentException.class, () -> new DirectionContext(target, new Goal(target, 1),
                policy, Map.of(), nullReserved));
        assertThrows(IllegalArgumentException.class, () -> DirectionDiagnostics.diagnostic("invalid_recipe",
                (RecipeId) null, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> DirectionDiagnostics.diagnostic("invalid_recipe",
                recipe.id(), Map.of("bad", 123L)));
        assertThrows(IllegalArgumentException.class, () -> DirectionDiagnostics.diagnostic("invalid_recipe",
                "node", Map.of("bad", new Object())));
        assertThrows(IllegalArgumentException.class, () -> DirectionDiagnostics.diagnostic("RTS-PLAN-999",
                "invalid_recipe", "node", Map.of()));
        // Diagnostics are immutable and carry only the frozen code/prefix for the supported reason.
        PlanDiagnostic diagnostic = DirectionDiagnostics.diagnostic("invalid_recipe", recipe.id(),
                Map.of("recipeId", recipe.id().canonical(), "flag", true, "index", 2));
        assertEquals("RTS-PLAN-002", diagnostic.code());
        assertEquals(PlanSeverity.WARN, diagnostic.severity());
        assertEquals(-1, diagnostic.stageIndex());
        assertEquals(recipe.id().canonical(), diagnostic.nodeKey());
        assertEquals("rts.automation.recipe.direction.diag.invalid_recipe", diagnostic.messageKey());
        assertThrows(UnsupportedOperationException.class, () -> diagnostic.args().put("x", "y"));
    }
}
