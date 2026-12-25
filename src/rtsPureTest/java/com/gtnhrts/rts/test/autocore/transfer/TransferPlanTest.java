package com.gtnhrts.rts.test.autocore.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.resource.ResourceKind;
import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.storage.TransferPlan;
import com.gtnhrts.rts.api.storage.TransferPolicy;
import com.gtnhrts.rts.api.storage.TransferStep;
import com.gtnhrts.rts.autocore.transfer.plan.SlotLayout;
import com.gtnhrts.rts.autocore.transfer.plan.SlotRule;
import com.gtnhrts.rts.autocore.transfer.plan.TransferDemand;
import com.gtnhrts.rts.autocore.transfer.plan.TransferPlanIssue;
import com.gtnhrts.rts.autocore.transfer.plan.TransferPlanRequest;
import com.gtnhrts.rts.autocore.transfer.plan.TransferPlanResult;
import com.gtnhrts.rts.autocore.transfer.plan.TransferPlanner;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class TransferPlanTest {

    private static final StorageId FROM_ID = new StorageId("storage:source");
    private static final StorageId TO_ID = new StorageId("storage:destination");
    private static final StorageRef FROM = new StorageRef(FROM_ID, "vanilla.chest");
    private static final StorageRef TO = new StorageRef(TO_ID, "vanilla.chest");
    private static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot", 0, "");
    private static final ItemKey GOLD = ItemKey.of("minecraft:gold_ingot", 0, "");
    private static final FluidKey WATER = FluidKey.of("water", "");
    private static final long OBSERVED = 100L;
    private static final long CREATED = 120L;
    private final TransferPlanner planner = new TransferPlanner();

    private static SlotRule itemSlot(int index, int capacity) {
        return new SlotRule(index, ResourceKind.ITEM, capacity, true, true);
    }

    private static SlotRule fluidSlot(int index, int capacity) {
        return new SlotRule(index, ResourceKind.FLUID, capacity, true, true);
    }

    private static StorageEntry entry(StorageId id, int slot, ResourceKey key, long amount,
            int slotCapacity, Confidence confidence) {
        return new StorageEntry(new SlotRef(id, slot), key, amount, key.unit(), slotCapacity,
                confidence, OBSERVED);
    }

    private static StorageSnapshot snapshot(StorageId id, Confidence confidence, List<StorageEntry> entries) {
        return new StorageSnapshot(id, OBSERVED, 2L, Source.DIRECT, confidence, entries, List.of());
    }

    private static StorageSnapshot snapshot(StorageId id, List<StorageEntry> entries) {
        return snapshot(id, Confidence.OBSERVED, entries);
    }

    private static SlotLayout layout(StorageId id, Confidence confidence, List<SlotRule> rules) {
        return new SlotLayout(id, OBSERVED, 2L, confidence, rules);
    }

    private static SlotLayout layout(StorageId id, List<SlotRule> rules) {
        return layout(id, Confidence.OBSERVED, rules);
    }

    private static TransferPolicy policy(boolean allowPartial, boolean wholeStack,
            boolean wholeContainer, int maxSteps) {
        return new TransferPolicy(MatchMode.EXACT, allowPartial, wholeStack, wholeContainer, maxSteps, 200);
    }

    private static TransferPolicy normal(boolean allowPartial) {
        return policy(allowPartial, false, false, 64);
    }

    private static TransferPlanRequest request(String id, StorageSnapshot from, SlotLayout fromLayout,
            StorageSnapshot to, SlotLayout toLayout, List<TransferDemand> demands, TransferPolicy policy,
            Map<ResourceKey, Integer> stacks, Map<ResourceKey, Long> keep,
            boolean fromPlayer, boolean toPlayer) {
        return new TransferPlanRequest(id, FROM, TO, from, to, fromLayout, toLayout, demands, policy,
                stacks, keep, fromPlayer, toPlayer, CREATED);
    }

    private static List<TransferPlanIssue> issues(TransferPlanResult result, String code) {
        return result.issues().stream().filter(issue -> issue.code().equals(code)).toList();
    }

    @Test
    void boundary01BatchCrossSlotsMovesOnlyRequestedAmountInDeterministicOrder() {
        StorageSnapshot from = snapshot(FROM_ID, List.of(
                entry(FROM_ID, 0, IRON, 64, 64, Confidence.CONFIRMED),
                entry(FROM_ID, 1, IRON, 64, 64, Confidence.CONFIRMED)));
        SlotLayout fromLayout = layout(FROM_ID, List.of(itemSlot(0, 64), itemSlot(1, 64)));
        StorageSnapshot to = snapshot(TO_ID, List.of());
        SlotLayout toLayout = layout(TO_ID, List.of(itemSlot(0, 64), itemSlot(1, 64)));
        TransferPlanRequest request = request("plan:batch", from, fromLayout, to, toLayout,
                List.of(new TransferDemand(IRON, 100L)), normal(false),
                Map.of(IRON, 64), Map.of(), false, false);

        TransferPlanResult result = planner.plan(request);
        assertTrue(result.complete());
        assertNotNull(result.plan());
        assertTrue(result.issues().isEmpty());
        assertEquals(100L, result.plannedByKey().get(IRON));
        assertEquals(0L, result.shortfallByKey().get(IRON));
        TransferPlan plan = result.plan();
        assertEquals("plan:batch", plan.planId());
        assertEquals(FROM, plan.from());
        assertEquals(TO, plan.to());
        assertEquals(normal(false), plan.policy());
        assertEquals(CREATED, plan.createdAtTick());
        assertEquals(2, plan.steps().size());
        TransferStep first = plan.steps().get(0);
        assertEquals(0, first.index());
        assertEquals(new SlotRef(FROM_ID, 0), first.from());
        assertEquals(new SlotRef(TO_ID, 0), first.to());
        assertEquals(IRON, first.key());
        assertEquals(64L, first.amount());
        assertEquals(Unit.COUNT, first.unit());
        assertFalse(first.wholeContainer());
        TransferStep second = plan.steps().get(1);
        assertEquals(1, second.index());
        assertEquals(new SlotRef(FROM_ID, 1), second.from());
        assertEquals(new SlotRef(TO_ID, 1), second.to());
        assertEquals(36L, second.amount());
        assertFalse(second.wholeContainer());
        assertEquals(100L, plan.steps().stream().mapToLong(TransferStep::amount).sum());

        TransferPlanResult again = planner.plan(request);
        assertEquals(result, again);
        assertEquals(result.issues(), List.of());
        assertEquals(List.of(100L), List.copyOf(result.plannedByKey().values()));
        assertEquals(List.of(0L), List.copyOf(result.shortfallByKey().values()));
        assertThrows(UnsupportedOperationException.class, () -> result.plannedByKey().put(IRON, 1L));
        assertThrows(UnsupportedOperationException.class, () -> result.plan().steps().clear());
    }

    @Test
    void boundary02WholeStackNeverSplitsAStackAndReports008WithHonestShortfall() {
        StorageSnapshot from = snapshot(FROM_ID, List.of(
                entry(FROM_ID, 0, IRON, 64, 64, Confidence.CONFIRMED),
                entry(FROM_ID, 1, IRON, 64, 64, Confidence.CONFIRMED)));
        SlotLayout fromLayout = layout(FROM_ID, List.of(itemSlot(0, 64), itemSlot(1, 64)));
        StorageSnapshot to = snapshot(TO_ID, List.of());
        SlotLayout toLayout = layout(TO_ID, List.of(itemSlot(0, 64), itemSlot(1, 64)));
        TransferPolicy partialStack = policy(true, true, false, 64);
        TransferPlanResult tooSmallDemand = planner.plan(request("plan:whole-50", from, fromLayout, to, toLayout,
                List.of(new TransferDemand(IRON, 50L)), partialStack, Map.of(IRON, 64), Map.of(), false, false));
        assertFalse(tooSmallDemand.complete());
        assertNull(tooSmallDemand.plan(), "a 64 stack cannot be split to satisfy 50");
        assertEquals(50L, tooSmallDemand.shortfallByKey().get(IRON));
        assertEquals("RTS-RES-008", tooSmallDemand.issues().get(0).code());
        assertEquals("wholeStack", tooSmallDemand.issues().get(0).detail());

        TransferPlanResult partial = planner.plan(request("plan:whole-partial", from, fromLayout, to, toLayout,
                List.of(new TransferDemand(IRON, 100L)), partialStack, Map.of(IRON, 64), Map.of(), false, false));
        assertFalse(partial.complete());
        assertNotNull(partial.plan(), "partial plan is allowed by policy");
        assertEquals(1, partial.plan().steps().size());
        assertEquals(64L, partial.plan().steps().get(0).amount());
        assertEquals(64L, partial.plannedByKey().get(IRON));
        assertEquals(36L, partial.shortfallByKey().get(IRON));
        assertEquals(1, issues(partial, "RTS-RES-008").size());
        assertEquals("wholeStack", issues(partial, "RTS-RES-008").get(0).detail());
        assertTrue(partial.issues().stream().noneMatch(i -> i.code().equals("RTS-RES-016")));

        TransferPlanResult refused = planner.plan(request("plan:whole-refused", from, fromLayout, to, toLayout,
                List.of(new TransferDemand(IRON, 100L)), policy(false, true, false, 64),
                Map.of(IRON, 64), Map.of(), false, false));
        assertFalse(refused.complete());
        assertNull(refused.plan(), "allowPartial=false must not expose a partial plan");
        assertEquals(0L, refused.plannedByKey().get(IRON));
        assertEquals(36L, refused.shortfallByKey().get(IRON));
        assertEquals("RTS-RES-008", refused.issues().get(0).code());
        assertEquals("rts.automation.transferplan.issue.008", refused.issues().get(0).messageKey());
        assertEquals(IRON, refused.issues().get(0).key());
    }

    @Test
    void boundary03DestinationCapacityLimitsBatchAndReports016() {
        StorageSnapshot from = snapshot(FROM_ID, List.of(
                entry(FROM_ID, 0, IRON, 64, 64, Confidence.CONFIRMED),
                entry(FROM_ID, 1, IRON, 36, 64, Confidence.CONFIRMED)));
        SlotLayout fromLayout = layout(FROM_ID, List.of(itemSlot(0, 64), itemSlot(1, 64)));
        StorageSnapshot occupiedQuarter = snapshot(TO_ID,
                List.of(entry(TO_ID, 0, IRON, 40, 64, Confidence.CONFIRMED)));
        SlotLayout toLayout = layout(TO_ID, List.of(itemSlot(0, 64)));
        TransferPlanResult result = planner.plan(request("plan:capacity", from, fromLayout,
                occupiedQuarter, toLayout, List.of(new TransferDemand(IRON, 100L)),
                normal(true), Map.of(IRON, 64), Map.of(), false, false));
        assertFalse(result.complete());
        assertNotNull(result.plan());
        assertEquals(1, result.plan().steps().size());
        assertEquals(24L, result.plan().steps().get(0).amount());
        assertEquals(24L, result.plannedByKey().get(IRON));
        assertEquals(76L, result.shortfallByKey().get(IRON));
        assertEquals(1, issues(result, "RTS-RES-016").size());
        assertEquals("capacity", issues(result, "RTS-RES-016").get(0).detail());
        assertEquals(new SlotRef(TO_ID, 0), result.plan().steps().get(0).to());
        assertTrue(issues(result, "RTS-RES-002").isEmpty());
        assertTrue(result.issues().stream().allMatch(i -> i.code().startsWith("RTS-RES-")));
        assertTrue(result.issues().stream().allMatch(i -> i.messageKey().startsWith("rts.automation.transferplan.issue.")));

        // Ordinary item mode fills the existing same-key remainder before an empty lower-index slot.
        StorageSnapshot partialAtHigherIndex = snapshot(TO_ID,
                List.of(entry(TO_ID, 1, IRON, 40, 64, Confidence.CONFIRMED)));
        SlotLayout twoSlots = layout(TO_ID, List.of(itemSlot(0, 64), itemSlot(1, 64)));
        TransferPlanResult priority = planner.plan(request("plan:partial-first", from, fromLayout,
                partialAtHigherIndex, twoSlots, List.of(new TransferDemand(IRON, 100L)),
                normal(true), Map.of(IRON, 64), Map.of(), false, false));
        assertFalse(priority.complete());
        assertNotNull(priority.plan());
        assertEquals(24L, priority.plan().steps().get(0).amount());
        assertEquals(new SlotRef(TO_ID, 1), priority.plan().steps().get(0).to());
        assertEquals(88L, priority.plannedByKey().get(IRON));
        assertEquals(12L, priority.shortfallByKey().get(IRON));
    }

    @Test
    void boundary04OccupiedDestinationSlotUsesMinStackAndSlotCapacityAndNeverGuessesZeroCapacity() {
        StorageSnapshot from = snapshot(FROM_ID, List.of(entry(FROM_ID, 0, IRON, 64, 64, Confidence.CONFIRMED)));
        SlotLayout fromLayout = layout(FROM_ID, List.of(itemSlot(0, 64)));
        // Same-key occupied slot with usable capacity 64 and amount 20: only 44 free.
        StorageSnapshot occupied = snapshot(TO_ID, List.of(entry(TO_ID, 0, IRON, 20, 64, Confidence.CONFIRMED)));
        SlotLayout toLayout = layout(TO_ID, List.of(itemSlot(0, 64)));
        TransferPlanResult limited = planner.plan(request("plan:occupied", from, fromLayout, occupied, toLayout,
                List.of(new TransferDemand(IRON, 50L)), normal(true), Map.of(IRON, 32), Map.of(), false, false));
        assertFalse(limited.complete());
        assertNotNull(limited.plan());
        assertEquals(12L, limited.plan().steps().get(0).amount(), "stackLimit 32 minus existing 20");
        assertEquals(38L, limited.shortfallByKey().get(IRON));
        assertEquals("capacity", issues(limited, "RTS-RES-016").get(0).detail());

        // Same-key occupied slot with slotCapacity=0 means unknown capacity: no free space here.
        StorageSnapshot unknownCapacity = snapshot(TO_ID, List.of(entry(TO_ID, 0, IRON, 10, 0, Confidence.CONFIRMED)));
        TransferPlanResult blocked = planner.plan(request("plan:unknown-capacity", from, fromLayout,
                unknownCapacity, layout(TO_ID, List.of(itemSlot(0, 64))),
                List.of(new TransferDemand(IRON, 20L)), normal(true), Map.of(IRON, 64), Map.of(), false, false));
        assertFalse(blocked.complete());
        assertNull(blocked.plan(), "no steps means refusal, not an executable empty plan");
        assertEquals(0L, blocked.plannedByKey().get(IRON));
        assertEquals(20L, blocked.shortfallByKey().get(IRON));
        assertEquals("RTS-RES-016", blocked.issues().get(0).code());
        assertEquals("capacity", blocked.issues().get(0).detail());
    }

    @Test
    void boundary05WholeContainerFluidUses1000mBUnitsAndRejectsNonMultipleDemandWith008() {
        StorageSnapshot from = snapshot(FROM_ID, List.of(entry(FROM_ID, 0, WATER, 1500, 4000, Confidence.CONFIRMED)));
        SlotLayout fromLayout = layout(FROM_ID, List.of(fluidSlot(0, 4000)));
        SlotLayout toLayout = layout(TO_ID, List.of(fluidSlot(0, 4000)));
        TransferPolicy wholeUnit = policy(true, false, true, 64);
        TransferPlanResult remainder = planner.plan(request("plan:fluid-whole", from, fromLayout,
                snapshot(TO_ID, List.of()), toLayout, List.of(new TransferDemand(WATER, 2000L)),
                wholeUnit, Map.of(), Map.of(), false, false));
        assertFalse(remainder.complete());
        assertNotNull(remainder.plan());
        assertEquals(1, remainder.plan().steps().size());
        TransferStep step = remainder.plan().steps().get(0);
        assertEquals(1000L, step.amount());
        assertEquals(Unit.MB, step.unit());
        assertEquals(WATER, step.key());
        assertTrue(step.wholeContainer());
        assertEquals(1000L, remainder.shortfallByKey().get(WATER));
        assertEquals("RTS-RES-002", remainder.issues().get(0).code());
        assertEquals("sourceUnavailable", remainder.issues().get(0).detail());
        assertEquals(1, remainder.issues().size());

        TransferPlanResult indivisible = planner.plan(request("plan:fluid-remainder", from, fromLayout,
                snapshot(TO_ID, List.of()), toLayout, List.of(new TransferDemand(WATER, 600L)),
                wholeUnit, Map.of(), Map.of(), false, false));
        assertFalse(indivisible.complete());
        assertNull(indivisible.plan());
        assertEquals(600L, indivisible.shortfallByKey().get(WATER));
        assertEquals(1, indivisible.issues().size());
        assertEquals("RTS-RES-008", indivisible.issues().get(0).code());
        assertEquals("wholeContainer", indivisible.issues().get(0).detail());
        assertEquals("rts.automation.transferplan.issue.008", indivisible.issues().get(0).messageKey());
    }

    @Test
    void boundary06FluidNormalModeMovesArbitraryMillibucketsWithoutWholeFlag() {
        StorageSnapshot from = snapshot(FROM_ID, List.of(entry(FROM_ID, 0, WATER, 1500, 4000, Confidence.CONFIRMED)));
        SlotLayout fromLayout = layout(FROM_ID, List.of(fluidSlot(0, 4000)));
        SlotLayout toLayout = layout(TO_ID, List.of(fluidSlot(0, 4000)));
        TransferPlanResult result = planner.plan(request("plan:fluid-normal", from, fromLayout,
                snapshot(TO_ID, List.of()), toLayout, List.of(new TransferDemand(WATER, 600L)),
                normal(false), Map.of(), Map.of(), false, false));
        assertTrue(result.complete());
        assertNotNull(result.plan());
        assertTrue(result.issues().isEmpty());
        assertEquals(1, result.plan().steps().size());
        assertEquals(600L, result.plan().steps().get(0).amount());
        assertEquals(Unit.MB, result.plan().steps().get(0).unit());
        assertFalse(result.plan().steps().get(0).wholeContainer());
        assertEquals(600L, result.plannedByKey().get(WATER));
        assertEquals(0L, result.shortfallByKey().get(WATER));
    }

    @Test
    void boundary07FluidDemandDoesNotConsumeItemStackOrCrossUnits() {
        StorageSnapshot from = snapshot(FROM_ID, List.of(entry(FROM_ID, 0, IRON, 64, 64, Confidence.CONFIRMED)));
        SlotLayout fromLayout = layout(FROM_ID, List.of(itemSlot(0, 64)));
        SlotLayout toLayout = layout(TO_ID, List.of(fluidSlot(0, 5000)));
        TransferPlanResult result = planner.plan(request("plan:no-conversion", from, fromLayout,
                snapshot(TO_ID, List.of()), toLayout, List.of(new TransferDemand(WATER, 500L)),
                normal(true), Map.of(IRON, 64), Map.of(), false, false));
        assertFalse(result.complete());
        assertNull(result.plan());
        assertEquals(0L, result.plannedByKey().get(WATER));
        assertEquals(500L, result.shortfallByKey().get(WATER));
        assertEquals(1, result.issues().size());
        assertEquals("RTS-RES-002", result.issues().get(0).code());
        assertEquals("sourceUnavailable", result.issues().get(0).detail());
        assertEquals(1, result.plannedByKey().size());
    }

    @Test
    void boundary08PlayerSourcePreservesKeepAmountAndPlayerTargetFillsToKeepAwareTarget() {
        SlotLayout playerSourceLayout = layout(FROM_ID, List.of(itemSlot(0, 64), itemSlot(1, 64)));
        StorageSnapshot playerSource = snapshot(FROM_ID, List.of(
                entry(FROM_ID, 0, IRON, 64, 64, Confidence.CONFIRMED),
                entry(FROM_ID, 1, IRON, 36, 64, Confidence.CONFIRMED)));
        SlotLayout destinationLayout = layout(TO_ID, List.of(itemSlot(0, 64), itemSlot(1, 64)));
        TransferPlanResult sourceKeep = planner.plan(request("plan:keep-source", playerSource, playerSourceLayout,
                snapshot(TO_ID, List.of()), destinationLayout, List.of(new TransferDemand(IRON, 100L)),
                normal(true), Map.of(IRON, 64), Map.of(IRON, 16L), true, false));
        assertFalse(sourceKeep.complete());
        assertNotNull(sourceKeep.plan());
        assertEquals(List.of(64L, 20L), sourceKeep.plan().steps().stream().map(TransferStep::amount).toList());
        assertEquals(84L, sourceKeep.plannedByKey().get(IRON));
        assertEquals(16L, sourceKeep.shortfallByKey().get(IRON));
        assertEquals("RTS-RES-002", sourceKeep.issues().get(0).code());
        assertEquals("playerKeep", sourceKeep.issues().get(0).detail());
        assertEquals(1, sourceKeep.issues().size());
        TransferPlanResult refusedKeep = planner.plan(request("plan:keep-refused", playerSource, playerSourceLayout,
                snapshot(TO_ID, List.of()), destinationLayout, List.of(new TransferDemand(IRON, 100L)),
                normal(false), Map.of(IRON, 64), Map.of(IRON, 16L), true, false));
        assertNull(refusedKeep.plan());
        assertEquals(16L, refusedKeep.shortfallByKey().get(IRON));
        assertEquals("playerKeep", refusedKeep.issues().get(0).detail());

        // Target already has 4, demand is 8, but keep=16 raises the target to 16: move 12 and finish at 16.
        StorageSnapshot playerTarget = snapshot(TO_ID, List.of(entry(TO_ID, 0, IRON, 4, 64, Confidence.CONFIRMED)));
        TransferPlanRequest raiseToKeep = request("plan:keep-target", playerSource, playerSourceLayout,
                playerTarget, destinationLayout, List.of(new TransferDemand(IRON, 8L)), normal(false),
                Map.of(IRON, 64), Map.of(IRON, 16L), false, true);
        TransferPlanResult raised = planner.plan(raiseToKeep);
        assertTrue(raised.complete());
        assertNotNull(raised.plan());
        assertEquals(1, raised.plan().steps().size());
        assertEquals(12L, raised.plan().steps().get(0).amount());
        assertEquals(new SlotRef(TO_ID, 0), raised.plan().steps().get(0).to());
        assertEquals(12L, raised.plannedByKey().get(IRON));
        assertEquals(0L, raised.shortfallByKey().get(IRON));
        assertTrue(raised.issues().isEmpty());

        // Existing 20 with demand 64 and keep 16 needs only 44 and leaves the occupied slot in place.
        StorageSnapshot existing20 = snapshot(TO_ID, List.of(entry(TO_ID, 0, IRON, 20, 64, Confidence.CONFIRMED)));
        TransferPlanResult topUp = planner.plan(request("plan:top-up", playerSource, playerSourceLayout,
                existing20, destinationLayout, List.of(new TransferDemand(IRON, 64L)), normal(false),
                Map.of(IRON, 64), Map.of(IRON, 16L), false, true));
        assertTrue(topUp.complete());
        assertEquals(44L, topUp.plan().steps().get(0).amount());
        assertEquals(0L, topUp.shortfallByKey().get(IRON));

        // Existing 80 already exceeds demand 64/keep 16: valid empty plan, no unrequested move.
        StorageSnapshot existing80 = snapshot(TO_ID, List.of(entry(TO_ID, 0, IRON, 80, 96, Confidence.CONFIRMED)));
        TransferPlanResult satisfied = planner.plan(request("plan:already-satisfied", playerSource, playerSourceLayout,
                existing80, layout(TO_ID, List.of(itemSlot(0, 96))),
                List.of(new TransferDemand(IRON, 64L)), normal(false), Map.of(IRON, 64),
                Map.of(IRON, 16L), false, true));
        assertTrue(satisfied.complete());
        assertNotNull(satisfied.plan());
        assertTrue(satisfied.plan().steps().isEmpty());
        assertEquals(0L, satisfied.plannedByKey().get(IRON));
        assertEquals(0L, satisfied.shortfallByKey().get(IRON));
        assertTrue(satisfied.issues().isEmpty());
    }

    @Test
    void boundary09UnusableObservationsEstimatedEntriesAndMismatchedFactsNeverProduceSteps() {
        StorageSnapshot from = snapshot(FROM_ID, List.of(entry(FROM_ID, 0, IRON, 64, 64, Confidence.CONFIRMED)));
        SlotLayout fromLayout = layout(FROM_ID, List.of(itemSlot(0, 64)));
        SlotLayout toLayout = layout(TO_ID, List.of(itemSlot(0, 64)));
        for (Confidence unusable : List.of(Confidence.UNKNOWN, Confidence.ESTIMATED)) {
            TransferPlanResult badFrom = planner.plan(request("plan:bad-from", snapshot(FROM_ID, unusable,
                    from.entries()), fromLayout, snapshot(TO_ID, List.of()), toLayout,
                    List.of(new TransferDemand(IRON, 10L)), normal(true), Map.of(IRON, 64), Map.of(), false, false));
            assertNull(badFrom.plan());
            assertEquals("RTS-RES-001", badFrom.issues().get(0).code());
            assertEquals("observationUnavailable", badFrom.issues().get(0).detail());
            TransferPlanResult badLayout = planner.plan(request("plan:bad-layout", from, fromLayout,
                    snapshot(TO_ID, List.of()), layout(TO_ID, Confidence.ESTIMATED, toLayout.slots()),
                    List.of(new TransferDemand(IRON, 10L)), normal(true), Map.of(IRON, 64), Map.of(), false, false));
            assertNull(badLayout.plan());
            assertEquals("RTS-RES-001", badLayout.issues().get(0).code());
        }
        TransferPlanResult estimatedSource = planner.plan(request("plan:estimated-source",
                snapshot(FROM_ID, List.of(entry(FROM_ID, 0, IRON, 64, 64, Confidence.ESTIMATED))), fromLayout,
                snapshot(TO_ID, List.of()), toLayout, List.of(new TransferDemand(IRON, 20L)),
                normal(true), Map.of(IRON, 64), Map.of(), false, false));
        assertNull(estimatedSource.plan());
        assertEquals(20L, estimatedSource.shortfallByKey().get(IRON));
        assertTrue(estimatedSource.issues().stream().anyMatch(i -> i.code().equals("RTS-RES-002")));

        TransferPlanResult estimatedOccupant = planner.plan(request("plan:estimated-dest", from, fromLayout,
                snapshot(TO_ID, List.of(entry(TO_ID, 0, IRON, 8, 64, Confidence.ESTIMATED))), toLayout,
                List.of(new TransferDemand(IRON, 20L)), normal(true), Map.of(IRON, 64), Map.of(), false, false));
        assertNull(estimatedOccupant.plan());
        assertEquals("RTS-RES-016", estimatedOccupant.issues().get(0).code());

        TransferPlanResult mismatch = planner.plan(request("plan:mismatch", from, fromLayout,
                snapshot(TO_ID, List.of()), new SlotLayout(TO_ID, OBSERVED, 3L, Confidence.OBSERVED,
                        toLayout.slots()), List.of(new TransferDemand(IRON, 20L)), normal(true),
                Map.of(IRON, 64), Map.of(), false, false));
        assertNull(mismatch.plan());
        assertEquals(1, mismatch.issues().size());
        assertEquals("RTS-RES-005", mismatch.issues().get(0).code());
        assertEquals("identityMismatch", mismatch.issues().get(0).detail());
    }

    @Test
    void boundary10InvalidInputsThrowWhileMalformedSlotsDuplicatesAndOverflowBecomeStableIssues() {
        assertThrows(IllegalArgumentException.class, () -> new TransferDemand(null, 1L));
        assertThrows(IllegalArgumentException.class, () -> new TransferDemand(IRON, 0L));
        assertThrows(IllegalArgumentException.class, () -> new TransferDemand(IRON, -1L));
        assertThrows(IllegalArgumentException.class, () -> new SlotRule(-1, ResourceKind.ITEM, 64, true, true));
        assertThrows(IllegalArgumentException.class, () -> new SlotRule(0, null, 64, true, true));
        assertThrows(IllegalArgumentException.class, () -> new SlotRule(0, ResourceKind.ITEM, 0, true, true));
        assertThrows(IllegalArgumentException.class, () -> new SlotLayout(FROM_ID, -1L, 2L, Confidence.OBSERVED, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new SlotLayout(FROM_ID, OBSERVED, -1L, Confidence.OBSERVED, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new SlotLayout(FROM_ID, OBSERVED, 2L, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new SlotLayout(FROM_ID, OBSERVED, 2L, Confidence.OBSERVED, null));
        assertThrows(IllegalArgumentException.class, () -> new TransferPlanIssue("BAD", "x", null, "detail"));
        assertThrows(IllegalArgumentException.class, () -> new TransferPlanIssue("RTS-RES-001", "wrong", null, "detail"));
        assertThrows(IllegalArgumentException.class, () -> new TransferPlanIssue("RTS-RES-001",
                "rts.automation.transferplan.issue.001", null, "free text with spaces"));

        StorageSnapshot from = snapshot(FROM_ID, List.of(entry(FROM_ID, 0, IRON, 64, 64, Confidence.CONFIRMED)));
        SlotLayout fromLayout = layout(FROM_ID, List.of(itemSlot(0, 64)));
        StorageSnapshot to = snapshot(TO_ID, List.of());
        SlotLayout toLayout = layout(TO_ID, List.of(itemSlot(0, 64)));
        List<TransferDemand> demand = List.of(new TransferDemand(IRON, 20L));
        Map<ResourceKey, Integer> stacks = Map.of(IRON, 64);
        assertThrows(IllegalArgumentException.class, () -> new TransferPlanRequest("", FROM, TO, from, to,
                fromLayout, toLayout, demand, normal(true), stacks, Map.of(), false, false, CREATED));
        assertThrows(IllegalArgumentException.class, () -> new TransferPlanRequest("plan:x", FROM,
                new StorageRef(FROM_ID, "other"), from, to, fromLayout, toLayout, demand, normal(true),
                stacks, Map.of(), false, false, CREATED));
        assertThrows(IllegalArgumentException.class, () -> new TransferPlanRequest("plan:x", FROM, TO, from, to,
                fromLayout, toLayout, demand, normal(true), stacks, Map.of(), true, true, CREATED));
        assertThrows(IllegalArgumentException.class, () -> new TransferPlanRequest("plan:x", FROM, TO, from, to,
                fromLayout, toLayout, List.of(new TransferDemand(IRON, 1L), new TransferDemand(IRON, 2L)),
                normal(true), stacks, Map.of(), false, false, CREATED));
        assertThrows(IllegalArgumentException.class, () -> new TransferPlanRequest("plan:x", FROM, TO, from, to,
                fromLayout, toLayout, demand, normal(true), Map.of(), Map.of(), false, false, CREATED));
        assertThrows(IllegalArgumentException.class, () -> new TransferPlanRequest("plan:x", FROM, TO, from, to,
                fromLayout, toLayout, demand, normal(true), stacks, Map.of(IRON, -1L), false, false, CREATED));
        assertThrows(IllegalArgumentException.class, () -> new TransferPlanRequest("plan:x", FROM, TO, from, to,
                fromLayout, toLayout, demand, normal(true), stacks, Map.of(), false, false, OBSERVED - 1L));
        assertThrows(IllegalArgumentException.class, () -> planner.plan(null));

        // Non-EXACT policy is a refused plan, not an input construction exception.
        TransferPolicy nonExact = new TransferPolicy(MatchMode.RECIPE_EQUIVALENT, true, false, false, 64, 200);
        TransferPlanResult policyRefusal = planner.plan(request("plan:match", from, fromLayout, to, toLayout,
                demand, nonExact, stacks, Map.of(), false, false));
        assertNull(policyRefusal.plan());
        assertFalse(policyRefusal.complete());
        assertEquals("RTS-RES-004", policyRefusal.issues().get(0).code());
        assertEquals("matchMode", policyRefusal.issues().get(0).detail());
        assertNull(policyRefusal.issues().get(0).key());

        // Virtual/foreign/unplanned slots are ignored with 003 and never clicked or guessed.
        StorageSnapshot virtualSlot = snapshot(FROM_ID, List.of(
                new StorageEntry(new SlotRef(FROM_ID, -1), IRON, 64L, Unit.COUNT, 64,
                        Confidence.CONFIRMED, OBSERVED)));
        TransferPlanResult virtualResult = planner.plan(request("plan:virtual", virtualSlot, fromLayout, to, toLayout,
                demand, normal(true), stacks, Map.of(), false, false));
        assertNull(virtualResult.plan());
        assertEquals("RTS-RES-003", issues(virtualResult, "RTS-RES-003").get(0).code());
        assertEquals("virtualSlot", issues(virtualResult, "RTS-RES-003").get(0).detail());
        assertEquals(List.of("RTS-RES-002", "RTS-RES-003"),
                virtualResult.issues().stream().map(TransferPlanIssue::code).toList());
        assertEquals(20L, virtualResult.shortfallByKey().get(IRON));
        StorageSnapshot unplanned = snapshot(FROM_ID, List.of(entry(FROM_ID, 9, IRON, 64, 64, Confidence.CONFIRMED)));
        TransferPlanResult unplannedResult = planner.plan(request("plan:unplanned", unplanned, fromLayout, to, toLayout,
                demand, normal(true), stacks, Map.of(), false, false));
        assertEquals("RTS-RES-003", issues(unplannedResult, "RTS-RES-003").get(0).code());
        assertEquals("nonPlannedSlot", issues(unplannedResult, "RTS-RES-003").get(0).detail());
        assertEquals(List.of("RTS-RES-002", "RTS-RES-003"),
                unplannedResult.issues().stream().map(TransferPlanIssue::code).toList());

        // Duplicate slot indexes are 015 data conflicts, not retried or merged.
        StorageSnapshot duplicateEntries = snapshot(FROM_ID, List.of(
                entry(FROM_ID, 0, IRON, 32, 64, Confidence.CONFIRMED),
                entry(FROM_ID, 0, IRON, 32, 64, Confidence.CONFIRMED)));
        TransferPlanResult duplicate = planner.plan(request("plan:duplicate", duplicateEntries, fromLayout,
                to, toLayout, demand, normal(true), stacks, Map.of(), false, false));
        assertNull(duplicate.plan());
        assertEquals("RTS-RES-015", duplicate.issues().get(0).code());
        assertEquals("duplicateSlot", duplicate.issues().get(0).detail());
        SlotLayout duplicateLayout = layout(FROM_ID, List.of(itemSlot(0, 64), itemSlot(0, 64)));
        TransferPlanResult layoutDuplicate = planner.plan(request("plan:layout-duplicate", from, duplicateLayout,
                to, toLayout, demand, normal(true), stacks, Map.of(), false, false));
        assertEquals("RTS-RES-015", layoutDuplicate.issues().get(0).code());
        assertEquals("duplicateLayoutSlot", layoutDuplicate.issues().get(0).detail());
        assertNull(layoutDuplicate.plan());

        // Addition overflow is diagnosed as 015 instead of wrapping negative.
        StorageSnapshot overflow = snapshot(FROM_ID, List.of(
                entry(FROM_ID, 0, IRON, Long.MAX_VALUE, 64, Confidence.CONFIRMED),
                entry(FROM_ID, 1, IRON, Long.MAX_VALUE, 64, Confidence.CONFIRMED)));
        TransferPlanResult overflowResult = planner.plan(request("plan:overflow", overflow,
                layout(FROM_ID, List.of(itemSlot(0, 64), itemSlot(1, 64))), to, toLayout,
                demand, normal(true), stacks, Map.of(), false, false));
        assertNull(overflowResult.plan());
        assertFalse(overflowResult.complete());
        assertTrue(overflowResult.issues().stream().anyMatch(i -> i.code().equals("RTS-RES-015")
                && i.detail().equals("overflow")));
    }

    @Test
    void maxStepsStopsAtConfiguredLimitAndReports016DetailMaxSteps() {
        StorageSnapshot from = snapshot(FROM_ID, List.of(
                entry(FROM_ID, 0, IRON, 64, 64, Confidence.CONFIRMED),
                entry(FROM_ID, 1, IRON, 64, 64, Confidence.CONFIRMED)));
        SlotLayout fromLayout = layout(FROM_ID, List.of(itemSlot(0, 64), itemSlot(1, 64)));
        SlotLayout toLayout = layout(TO_ID, List.of(itemSlot(0, 64), itemSlot(1, 64)));
        TransferPlanResult partial = planner.plan(request("plan:max-steps", from, fromLayout,
                snapshot(TO_ID, List.of()), toLayout, List.of(new TransferDemand(IRON, 100L)),
                policy(true, false, false, 1), Map.of(IRON, 64), Map.of(), false, false));
        assertFalse(partial.complete());
        assertNotNull(partial.plan());
        assertEquals(1, partial.plan().steps().size());
        assertEquals(64L, partial.plan().steps().get(0).amount());
        assertEquals(64L, partial.plannedByKey().get(IRON));
        assertEquals(36L, partial.shortfallByKey().get(IRON));
        assertEquals(1, partial.issues().size());
        assertEquals("RTS-RES-016", partial.issues().get(0).code());
        assertEquals("maxSteps", partial.issues().get(0).detail());

        TransferPlanResult refused = planner.plan(request("plan:max-steps-refused", from, fromLayout,
                snapshot(TO_ID, List.of()), toLayout, List.of(new TransferDemand(IRON, 100L)),
                policy(false, false, false, 1), Map.of(IRON, 64), Map.of(), false, false));
        assertNull(refused.plan());
        assertEquals(36L, refused.shortfallByKey().get(IRON));
        assertEquals("maxSteps", refused.issues().get(0).detail());
    }

    @Test
    void multipleDemandsShareEmptyDestinationCapacityAndNeverOverCommitASlot() {
        StorageSnapshot from = snapshot(FROM_ID, List.of(
                entry(FROM_ID, 0, IRON, 64, 64, Confidence.CONFIRMED),
                entry(FROM_ID, 1, GOLD, 64, 64, Confidence.CONFIRMED)));
        SlotLayout fromLayout = layout(FROM_ID, List.of(itemSlot(0, 64), itemSlot(1, 64)));
        SlotLayout toLayout = layout(TO_ID, List.of(itemSlot(0, 64)));
        TransferPlanResult result = planner.plan(request("plan:shared-destination", from, fromLayout,
                snapshot(TO_ID, List.of()), toLayout,
                List.of(new TransferDemand(IRON, 64L), new TransferDemand(GOLD, 64L)),
                normal(true), Map.of(IRON, 64, GOLD, 64), Map.of(), false, false));
        assertFalse(result.complete());
        assertNotNull(result.plan());
        assertEquals(1, result.plan().steps().size());
        assertEquals(IRON, result.plan().steps().get(0).key());
        assertEquals(64L, result.plannedByKey().get(IRON));
        assertEquals(0L, result.shortfallByKey().get(IRON));
        assertEquals(0L, result.plannedByKey().get(GOLD));
        assertEquals(64L, result.shortfallByKey().get(GOLD));
        assertEquals(List.of(IRON, GOLD), new ArrayList<>(result.plannedByKey().keySet()));
        assertEquals("RTS-RES-016", result.issues().get(0).code());
        assertEquals(GOLD, result.issues().get(0).key());
        assertEquals("capacity", result.issues().get(0).detail());
    }
}
