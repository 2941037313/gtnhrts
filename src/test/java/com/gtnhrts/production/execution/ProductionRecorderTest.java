package com.gtnhrts.production.execution;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ProductionRecorderTest {
    private final ItemKey sand = ItemKey.of("minecraft:sand");
    private final ItemKey glass = ItemKey.of("minecraft:glass");
    private final BlockPos3 pos = new BlockPos3(2, 60, 4);
    private final WorldStation furnace = WorldStation.vanillaFurnace(pos);
    private final List<ProductionRecorder.Event> events = new ArrayList<>();
    private final ProductionRecorder recorder = new ProductionRecorder("order/../1", events::add);

    private ProductionPlan plan() {
        var recipe = new RecipeStep("smelt", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                List.of(IngredientSpec.consumed(sand, 1)), List.of(), false, glass, 1, List.of());
        var step = new ProductionPlan.PlannedStage(0, recipe, furnace, 2, 2, Map.of(sand, 2), List.of(), Set.of());
        return ProductionPlan.ok(glass, 2, List.of(step), Map.of(sand, 2), Map.of(sand, 2), null);
    }

    @Test void initialStockKeepsOrderInputsToolsCarriersAndAgeButOnlyCountsUnrelatedEntries() {
        var filter = new ProductionSnapshot.OrderStock();
        ProductionSnapshot.plan(plan(), filter);
        filter.include(ItemKey.of("test:tool", ItemKey.WILDCARD_META));
        filter.include(ItemKey.fluid("water"));
        var cell = ItemKey.of("IC2:itemFluidCell#fluid=water");
        var empty = ItemKey.of("IC2:itemFluidCell");
        var tool = ItemKey.of("test:tool", 42);
        var stock = new LinkedHashMap<ItemKey, Integer>();
        stock.put(sand, 1);
        stock.put(glass, 2);
        stock.put(cell, 3);
        stock.put(empty, 4);
        stock.put(tool, 5);
        stock.put(ItemKey.of("IC2:itemFluidCell#fluid=oil"), 6);
        for (int i = 0; i < 5000; i++) stock.put(ItemKey.of("test:other", i), i);
        var storage = new ProductionSnapshot.Storage(filter);
        storage.add(pos, stock, true);
        storage.add(new BlockPos3(0, 0, 0), Map.of(ItemKey.of("test:other"), 1), false);
        stock.clear();
        assertEquals(Map.of("locations", 2, "entries", 5007L), storage.totals());
        assertEquals(1, storage.contents().size());
        var row = (Map<?, ?>) storage.contents().get(0);
        assertEquals(true, row.get("olderThan60s"));
        assertEquals(Map.of(sand.canonicalKey(), 1, glass.canonicalKey(), 2, cell.canonicalKey(), 3,
                empty.canonicalKey(), 4, tool.canonicalKey(), 5), row.get("items"));
    }

    @Test void weightStopsAtEachBudgetAndChargesLongKeysInPrecountedAmounts() {
        var huge = new java.util.AbstractList<>() {
            public int size() { return 1_000_000; }
            public Object get(int i) { return fail("oversized list should not be walked"); }
        };
        var amounts = ProductionSnapshot.amounts(Map.of(ItemKey.of("test:" + "x".repeat(600000)), 1));
        for (long budget : new long[]{1L << 20, 2L << 20, 8L << 20}) {
            assertTrue(ProductionRecorder.weight(huge, budget) > budget);
            assertTrue(ProductionRecorder.weight(Map.of("outer", huge), budget) > budget);
            long uncached = ProductionRecorder.weight(Map.copyOf(amounts), budget);
            long cached = ProductionRecorder.weight(amounts, budget);
            assertEquals(uncached > budget, cached > budget);
            if (cached <= budget) assertEquals(uncached, cached);
        }
        assertTrue(ProductionRecorder.weight(amounts, 1 << 20) > 1 << 20);
    }

    private List<String> kinds() {
        return events.stream().map(ProductionRecorder.Event::kind).toList();
    }

    @Test void replanKeepsOrderAndSeparatesRunsAndPlanRevisions() {
        var plan = plan();
        recorder.begin(null, plan, List.of(furnace), 3, false, false);
        recorder.lifecycle("PAUSED", "hold");
        recorder.lifecycle("PAUSED", "hold");
        recorder.lifecycle("RUNNING", null);
        recorder.revised(plan);
        recorder.finish("REPLANNED", null);
        recorder.finish("CANCELED", null);
        assertEquals(List.of("OPEN", "PLAN", "INITIAL", "PAUSED", "RUNNING", "PLAN_CHANGED", "REPLANNED"), kinds());
        assertEquals(1, events.get(6).revision());
        var original = events.get(0);
        var next = new ProductionRecorder("order/../1", events::add);
        next.begin(null, plan, List.of(furnace), 3, true, false);
        assertEquals(original.order(), events.get(7).order());
        assertNotEquals(original.run(), events.get(7).run());
        assertEquals(1, events.get(7).sequence());
        var json = new JsonParser().parse(new Gson().toJson(events.get(1))).getAsJsonObject();
        var stage = json.getAsJsonObject("data").getAsJsonArray("stages").get(0).getAsJsonObject();
        assertEquals(2, stage.getAsJsonObject("inputs").get(sand.canonicalKey()).getAsInt());
        assertEquals(400, stage.get("criticalTicks").getAsInt());
        assertFalse(json.toString().contains("order/../1"));
    }

    @Test void archiveIsScopedToTheJobAndFrozenAtCaptureEvenAfterPauseAndFinish() {
        assertNull(recorder.archive());
        recorder.begin(null, plan(), List.of(furnace), 2, false, false);
        recorder.enter(null, 12);
        ProductionRecorder.Archive paused;
        try {
            recorder.revised(plan());
            recorder.reservations("SOLID_RESERVE", 1, Map.of(sand, 1), List.of());
            recorder.beginDecision();
            recorder.selected(0, "LAUNCH");
            recorder.endDecision("smelt", true);
            recorder.lifecycle("PAUSED", "hold");
            recorder.checkpoint(null, new boolean[1], Map.of(), true);
            paused = ProductionRecorder.currentArchive();
        } finally {
            recorder.leave();
        }
        assertNotNull(paused.initialState());
        assertEquals("STATE", paused.state().kind());
        assertEquals("PLAN_CHANGED", paused.plan().kind());
        assertEquals("DISPATCH", paused.decisions().get(0).kind());
        assertTrue(paused.reservations().containsKey("SOLID_RESERVE"));
        assertNull(ProductionRecorder.currentArchive());
        recorder.finish("FAILED", "cause");
        var closed = recorder.archive();
        assertEquals("FAILED", closed.summary().kind());
        assertNull(paused.summary());
        assertThrows(UnsupportedOperationException.class, paused.actions()::clear);
        var other = new ProductionRecorder("other", events::add);
        other.begin(null, plan(), List.of(furnace), 2, false, false);
        assertNotEquals(closed.metadata().run(), other.archive().metadata().run());
        assertTrue(other.archive().actions().isEmpty());
    }

    @Test void boundedRingsKeepRecentEventsAndLatestReservationsWhenTheSinkIsFull() {
        var local = new ProductionRecorder("x", event -> false);
        local.begin(null, plan(), List.of(furnace), 2, false, false);
        local.reservations("CARRIED_RESERVE", -1, Map.of(glass, 2), null);
        for (int i = 1; i <= 400; i++) {
            local.clock(i);
            local.received(0, i);
            local.transfer("FETCH", pos, sand, i);
            local.beginDecision();
            local.selected(0, "LAUNCH");
            local.endDecision("smelt", true);
            local.fuel(0, i, 0, 0, 0, 0);
        }
        var snapshot = local.archive();
        for (var ring : List.of(snapshot.actions(), snapshot.decisions(), snapshot.transfers(), snapshot.machines())) {
            assertEquals(256, ring.size());
            assertEquals(145, ring.get(0).jobTick());
            assertEquals(400, ring.get(255).jobTick());
        }
        assertEquals(1, snapshot.reservations().size());
        local.lifecycle("PAUSED", "x".repeat(600_000));
        assertEquals(256, local.archive().actions().size());
        assertEquals("OUTPUT_CONFIRMED", local.archive().actions().get(255).kind());
    }

    @Test void identicalWaitRecordedOnceUntilReasonOrActionChanges() {
        for (int i = 0; i < 200; i++) {
            recorder.clock(i);
            recorder.beginDecision();
            recorder.choice(0, "NO_STATION", null);
            recorder.endDecision(i < 150 ? "IN_FLIGHT" : "STATION_BUSY", false);
        }
        recorder.beginDecision();
        recorder.selected(0, "LAUNCH");
        recorder.startAction("Fetch", 0, pos, false, false, null);
        recorder.endDecision("Fetch", true);
        recorder.endAction("DONE", null);
        assertEquals(List.of("WAIT_BEGIN", "WAIT_END", "WAIT_BEGIN", "WAIT_END", "START", "DISPATCH", "DONE"), kinds());
        assertEquals(150, events.get(1).jobTick());
        assertEquals(1, events.get(5).action());
        for (int i = 0; i < events.size(); ++i) assertEquals(i + 1, events.get(i).sequence());
    }

    @Test void mixedPickupAndReservationDoNotDoubleCountOrLeakToManualWork() {
        var plan = plan();
        var reservations = new JobReservations(plan, new boolean[1], new HashMap<>());
        var baseline = reservations.solidReservationsExcluding(-1);
        var clay = ItemKey.of("minecraft:clay_ball");
        var coal = ItemKey.of("minecraft:coal");
        recorder.enter(null, 12);
        try {
            var actual = reservations.solidReservationsExcluding(-1);
            assertEquals(baseline, actual);
            actual.clear();
            recorder.startAction("StorageFetchAction", 0, pos, false, false, null);
            ProductionRecorder.observe(r -> r.transfer("FETCH", pos, clay, 64));
            ProductionRecorder.observe(r -> r.transfer("FETCH", pos, coal, 1));
            recorder.endAction("DONE", null);
        } finally {
            recorder.leave();
        }
        ProductionRecorder.observe(r -> fail("leaked job scope"));
        assertEquals(List.of("SOLID_RESERVE", "START", "FETCH", "FETCH", "DONE"), kinds());
        assertTrue(new Gson().toJson(events.get(0)).contains(sand.canonicalKey()));
        assertEquals(64, ((Map<?, ?>) events.get(2).data()).get("amount"));
        assertEquals(coal.canonicalKey(), ((Map<?, ?>) events.get(3).data()).get("key"));
        assertEquals(events.get(2).action(), events.get(3).action());
    }

    @Test void sinkFailureIsIsolatedAndNextEventExposesMissingData() {
        var recording = new ProductionRecorder(null, event -> {
            if (event.sequence() == 1) throw new IllegalStateException("I/O failure");
            if (event.sequence() == 2) return false;
            return events.add(event);
        });
        recording.startAction("work", 0, pos, true, false, null);
        recording.endAction("FAILED", "test");
        recording.finish("FAILED", null);
        assertEquals(1, events.size());
        assertEquals(3, events.get(0).sequence());
        assertEquals(2, events.get(0).dropped());
    }

    @Test void repeatedReceiptIsNotCreditedAgainOrConfusedWithStageCompletion() {
        var timing = new JobTiming(1);
        recorder.enter(null, 10);
        try {
            for (int amount : List.of(0, 2, 2, 1, 4)) timing.received(0, amount);
            recorder.completed(0);
        } finally {
            recorder.leave();
        }
        assertEquals(List.of("OUTPUT_CONFIRMED", "OUTPUT_CONFIRMED", "STAGE_COMPLETED"), kinds());
        assertEquals(4, ((Map<?, ?>) events.get(1).data()).get("cumulative"));
    }

    @Test void machineHistoryAndCheckpointsAreCopiesAndNotTickSpam() {
        var run = new ActiveMachineRun(plan().stages.get(0), furnace, 6);
        var machines = new LinkedHashMap<Integer, ActiveMachineRun>();
        machines.put(0, run);
        for (int tick = 1; tick <= 1200; tick++) {
            recorder.clock(tick);
            recorder.activity(run, tick < 10 ? 1 : 0);
            recorder.checkpoint(null, new boolean[1], machines, false);
        }
        var json = new Gson().toJson(events);
        run.collectedOutput = 2;
        run.remainingItemsToLoad.clear();
        machines.clear();
        assertEquals(json, new Gson().toJson(events));
        assertEquals(List.of("OBSERVED", "OBSERVED", "STATE"), kinds());
    }

    @Test void recordingNeedsNoStrategyAndTreatsRuleNamesAsData() {
        recorder.begin(null, plan(), List.of(furnace), 2, false, false);
        var metadata = (Map<?, ?>) events.get(0).data();
        assertFalse(metadata.containsKey("strategy"));
        assertFalse(metadata.containsKey("strategyRevision"));
        recorder.beginDecision();
        recorder.choice(0, "CUSTOM_CHECK", Map.of("value", 5));
        recorder.selected(0, "CUSTOM_RULE");
        recorder.endDecision("machine", true);
        var event = events.get(events.size() - 1);
        assertEquals("DISPATCH", event.kind());
        var data = (Map<?, ?>) event.data();
        assertEquals("CUSTOM_RULE", data.get("selectedRule"));
        assertEquals(2, ((List<?>) data.get("choices")).size());
    }
}
