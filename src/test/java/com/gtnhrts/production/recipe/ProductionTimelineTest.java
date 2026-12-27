package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ProductionTimelineTest {
    private final ItemKey part = ItemKey.of("test:part");
    private final WorldStation first = machine(1, 1), second = machine(2, 1);

    private WorldStation machine(int x, int tier) {
        return WorldStation.gtMachine(new BlockPos3(x, 64, 0), "gt.recipe.macerator", "Mill", tier, 1, -1);
    }

    private ProductionPlan.PlannedStage step(int i, WorldStation station, int ticks, Integer... deps) {
        var recipe = new RecipeStep("part" + i, station == null ? RecipeStep.Kind.CRAFTING_2X2 : RecipeStep.Kind.GT_MACHINE,
                station == null ? "workbench" : station.machineId, 1, -1, ticks,
                List.of(), List.of(), false, part, 10, List.of());
        return new ProductionPlan.PlannedStage(i, recipe, station, 1, 10, Map.of(), List.of(), Set.of(deps));
    }

    private ProductionPlan order(ProductionPlan.PlannedStage... stages) {
        return ProductionPlan.ok(part, 10, List.of(stages), Map.of(), Map.of(), null);
    }

    private ProductionPlan.PlannedStage withTools(ProductionPlan.PlannedStage stage, ItemKey... tools) {
        return new ProductionPlan.PlannedStage(stage.stageIndex, stage.recipe, stage.station, stage.batches,
                stage.expectedOutputCount, stage.consumedInputs, List.of(tools), stage.dependsOn);
    }

    @Test void oneCarriedMoldAcrossTwoMachinesFollowsTheCriticalPathAndActualHolder() {
        var mold = ItemKey.of("test:mold");
        var plan = order(withTools(step(0, first, 400), mold), withTools(step(1, second, 100), mold),
                step(2, machine(3, 1), 500, 1));
        var preview = plan.timeline();
        assertEquals(0, preview.startInTicks(1));
        assertEquals(100, preview.startInTicks(0));
        assertEquals(1, preview.waitsFor(0));
        assertEquals(600, preview.remainingTicks());
        var live = new ProductionTimeline(plan, i -> i == 0
                ? new ProductionTimeline.Observation(false, 40, 40, 0, first, 1) : null);
        assertEquals(360, live.startInTicks(1));
        assertEquals(0, live.waitsFor(1));
        assertEquals(960, live.remainingTicks());
        var done = new ProductionTimeline(plan, i -> i == 0
                ? new ProductionTimeline.Observation(true, 400, 400, 10, first, 1) : null);
        assertEquals(0, done.startInTicks(1));
        assertEquals(-1, done.waitsFor(1));
    }

    @Test void aBusyMoldDoesNotBlockOtherReadyWorkOnTheFreedMachine() {
        var mold = ItemKey.of("test:mold");
        var drill = ItemKey.of("test:drill");
        var plan = order(withTools(step(0, first, 600), mold), withTools(step(1, second, 100), drill),
                withTools(step(2, second, 400), mold), withTools(step(3, second, 200), drill));
        var live = new ProductionTimeline(plan, i -> i == 1
                ? new ProductionTimeline.Observation(false, 1, 0, 0, second, 1) : null);
        assertEquals(0, live.startInTicks(1));
        assertEquals(100, live.startInTicks(3));
        assertEquals(1, live.waitsFor(3));
        assertEquals(600, live.startInTicks(2));
        assertEquals(0, live.waitsFor(2));
        assertEquals(1000, live.remainingTicks());
    }

    @Test void aStepWaitingForTwoToolsCannotReserveEitherOneInAdvance() {
        var a = ItemKey.of("test:a");
        var b = ItemKey.of("test:b");
        var plan = order(withTools(step(0, first, 600), a), withTools(step(1, second, 400), b, a),
                withTools(step(2, machine(3, 1), 300), b));
        assertEquals(0, plan.timeline().startInTicks(2));
        assertEquals(600, plan.timeline().startInTicks(1));
        assertEquals(1000, plan.timeline().remainingTicks());
    }

    @Test void newlyUnlockedBranchCompetesWithToolWaitersAtTheSameTick() {
        var mold = ItemKey.of("test:mold");
        var plan = order(withTools(step(0, first, 100), mold), withTools(step(1, second, 500), mold),
                step(2, machine(3, 1), 100), withTools(step(3, machine(4, 1), 10, 2), mold),
                step(4, machine(5, 1), 900, 3));
        var live = new ProductionTimeline(plan, i -> i == 0
                ? new ProductionTimeline.Observation(false, 1, 0, 0, first, 1) : null);
        assertEquals(100, live.startInTicks(3));
        assertEquals(110, live.startInTicks(1));
        assertEquals(3, live.waitsFor(1));
        assertEquals(1010, live.remainingTicks());
    }

    @Test void wildcardReleaseLetsDistinctMoldsRunTogetherButNeverSharesTheSameMold() {
        var wildcard = ItemKey.of("test:mold", ItemKey.WILDCARD_META);
        var a = ItemKey.of("test:mold", 1);
        var b = ItemKey.of("test:mold", 2);
        var plan = order(withTools(step(0, first, 100), wildcard), withTools(step(1, second, 500), a),
                withTools(step(2, machine(3, 1), 400), b), withTools(step(3, machine(4, 1), 200), a));
        var live = new ProductionTimeline(plan, i -> i == 0
                ? new ProductionTimeline.Observation(false, 1, 0, 0, first, 1) : null);
        assertEquals(100, live.startInTicks(1));
        assertEquals(100, live.startInTicks(2));
        assertEquals(600, live.startInTicks(3));
        assertEquals(800, live.remainingTicks());
        assertEquals(700, plan.timeline().startInTicks(0));
    }

    @Test void bareTinkersToolMatchesAnAssembledToolInEitherDirection() {
        var bare = ItemKey.of("TConstruct:chisel");
        var assembled = ItemKey.of("TConstruct:chisel#tic=1,2,3");
        for (var tool : List.of(bare, assembled)) {
            var other = tool == bare ? assembled : bare;
            var preview = order(withTools(step(0, first, 500), tool), withTools(step(1, second, 400), other)).timeline();
            assertEquals(500, preview.startInTicks(1));
            assertEquals(900, preview.remainingTicks());
        }
    }

    @Test void choosesTheLimitingStepOnTheLongestChainRatherThanAnUnrelatedSlowerStep() {
        var plan = order(step(0, first, 120), step(1, second, 180), step(2, first, 100, 0),
                step(3, null, 10, 1, 2));
        assertSame(plan.timeline(), plan.timeline());
        assertEquals(230, plan.timeline().remainingTicks());
        assertEquals(0, plan.timeline().bottleneck());
        assertEquals(ProductionTimeline.State.PENDING, plan.timeline().step(0).state());
        var busy = new ProductionTimeline(plan, i -> switch (i) {
            case 0 -> new ProductionTimeline.Observation(true, 125, 105, 10, first, 1);
            case 1 -> new ProductionTimeline.Observation(false, 98, 90, 3, second, 1);
            default -> null;
        });
        assertEquals(110, busy.remainingTicks());
        assertEquals(2, busy.bottleneck());
        assertEquals(50, busy.step(1).percent());
        assertTrue(busy.step(1).estimated());
        assertEquals(98, busy.step(1).elapsed());
        assertEquals(100, busy.step(0).percent());
        assertEquals(230, plan.timeline().remainingTicks());
    }

    @Test void onePhysicalMachineAndOnePlayerEachProcessSerially() {
        var plan = order(step(0, first, 400), step(1, machine(1, 1), 200),
                step(2, null, 70, 0, 1), step(3, null, 10, 0, 1));
        assertEquals(680, plan.timeline().remainingTicks());
        var reassigned = new ProductionTimeline(plan, i -> i != 1 ? null :
                new ProductionTimeline.Observation(false, 120, 25, 5, machine(3, 2), 1));
        assertEquals(480, reassigned.remainingTicks());
        assertEquals(100, reassigned.step(1).duration());
        assertEquals(50, reassigned.step(1).remaining());
        assertFalse(reassigned.step(1).estimated());
    }

    @Test void differentControllersSharingOnePhysicalPortCannotOverlapEvenAfterLiveReassignment() {
        var shared = new BlockPos3(5, 64, 3);
        var one = WorldStation.gtMultiblock(new BlockPos3(2, 64, 0), "gt.recipe.macerator", "Mill", 1, 104, 0,
                false, List.of(), List.of(shared), List.of(), List.of(), List.of());
        var two = WorldStation.gtMultiblock(new BlockPos3(6, 64, 0), "gt.recipe.macerator", "Mill", 1, 104, 0,
                false, List.of(), List.of(), List.of(shared), List.of(), List.of());
        var plan = order(step(0, one, 120), step(1, two, 480));
        assertEquals(600, plan.timeline().remainingTicks());
        assertEquals(1, plan.timeline().waitsFor(0));
        var free = new ProductionTimeline(plan, i -> i == 0 ?
                new ProductionTimeline.Observation(false, 15, 10, 0, first, 1) : null);
        assertEquals(480, free.remainingTicks());
        var claimed = new ProductionTimeline(plan, i -> i == 0 ?
                new ProductionTimeline.Observation(false, 15, 10, 0, one, 1) : null);
        assertEquals(590, claimed.remainingTicks());
        assertEquals(0, claimed.waitsFor(1));
    }

    @Test void aFullWorkbenchGridCountsAsOneFillAndPickupForTheBottleneck() {
        var item = ItemKey.of("test:input");
        var unit = new IngredientSpec(List.of(item), 1, false, false, -1, "");
        var grid = java.util.Collections.nCopies(9, unit);
        var recipe = new RecipeStep("craft:grid", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, grid, grid, true, part, 1, List.of());
        var full = new ProductionPlan.PlannedStage(1, recipe, null, 64, 64, Map.of(item, 576),
                List.of(), Set.of(0));
        var last = new ProductionPlan.PlannedStage(2, recipe, null, 1, 1, Map.of(item, 9),
                List.of(), Set.of(0));
        var schedule = order(step(0, first, 50), full, last).timeline();
        assertEquals(110, schedule.remainingTicks());
        assertEquals(30, schedule.step(1).duration());
        assertEquals(schedule.step(1).duration(), schedule.step(2).duration());
        assertEquals(0, schedule.bottleneck());
    }

    @Test void anIdleMachineCanWorkWhileAnEarlierJobStillNeedsMaterials() {
        var plan = order(step(0, first, 140), step(1, second, 90, 0), step(2, second, 120));
        assertEquals(230, plan.timeline().remainingTicks());
        assertEquals(0, plan.timeline().bottleneck());
    }

    @Test void evenOverdueWorkNeverReportsCompletionBeforeAReceipt() {
        var plan = order(step(0, first, 20));
        var pending = new ProductionTimeline(plan, i -> new ProductionTimeline.Observation(false, 400, 340, 9, first, 1));
        assertEquals(ProductionTimeline.State.ACTIVE, pending.step(0).state());
        assertEquals(99, pending.step(0).percent());
        assertTrue(pending.overdue());
        assertTrue(pending.remainingTicks() > 0);
        var done = new ProductionTimeline(plan, i -> new ProductionTimeline.Observation(true, 501, 340, 10, first, 1));
        assertEquals(0, done.remainingTicks());
        assertEquals(-1, done.bottleneck());
        assertEquals(-1, order().timeline().bottleneck());
    }

    @Test void veryLargeOrdersDoNotWrapOrCollapseToTheIntegerTickLimit() {
        assertEquals(3L * Integer.MAX_VALUE, order(step(0, first, Integer.MAX_VALUE),
                step(1, first, Integer.MAX_VALUE), step(2, first, Integer.MAX_VALUE)).timeline().remainingTicks());
        assertEquals(Long.MAX_VALUE, ProductionTimeline.add(Long.MAX_VALUE - 42, 65));
    }

    @Test void releasesOneTwoAndFourTogetherAndWaitsOnlyAtTheirJoins() {
        // 1 + 2 -> 3, 3 + 4 -> 7. Electrolysis (2) takes forty minutes.
        int min = 20 * 60;
        var plan = order(step(0, first, 5 * min), step(1, second, 40 * min),
                step(2, first, 5 * min, 0, 1), step(3, machine(3, 1), 25 * min),
                step(4, null, 15 * min, 2, 3));
        var schedule = plan.timeline();
        assertEquals(0, schedule.startInTicks(0));
        assertEquals(0, schedule.startInTicks(1));
        assertEquals(0, schedule.startInTicks(3));
        assertEquals(40 * min, schedule.startInTicks(2));
        assertEquals(45 * min, schedule.startInTicks(4));
        assertEquals(60 * min, schedule.remainingTicks());
        assertEquals(1, schedule.bottleneck());
        assertEquals(1, schedule.waitsFor(2));
        assertEquals(2, schedule.waitsFor(4));
        assertEquals(25 * min, plan.criticalPathTicks(1, 5 * min));
    }

    @Test void freesTheMachineForTheLongestReadyBranchUsingAllSimultaneousReceipts() {
        var plan = order(step(0, first, 120), step(1, first, 200), step(2, second, 120),
                step(3, first, 10, 2), step(4, second, 800, 3));
        var running = new ProductionTimeline(plan, i -> i == 0
                ? new ProductionTimeline.Observation(false, 1, 0, 0, first, 1) : null);
        assertEquals(120, running.startInTicks(3));
        assertEquals(130, running.startInTicks(1));
        assertEquals(3, running.waitsFor(1));
        assertEquals(930, running.remainingTicks());
        assertEquals(4, running.bottleneck());
    }

    @Test void totalProgressUsesWorkAndCannotCompleteWithoutTheLastReceipt() {
        var plan = order(step(0, first, 10), step(1, second, 990));
        assertEquals(0, plan.timeline().workPercent());
        var oneDone = new ProductionTimeline(plan, i -> i == 0
                ? new ProductionTimeline.Observation(true, 10, 10, 10, first, 1) : null);
        assertEquals(1, oneDone.workPercent());
        var waiting = new ProductionTimeline(plan, i ->
                new ProductionTimeline.Observation(i == 0, 1000, 1000, 10, null, 1));
        assertEquals(99, waiting.workPercent());
        assertEquals(100, new ProductionTimeline(plan, i ->
                new ProductionTimeline.Observation(true, 1000, 1000, 10, null, 1)).workPercent());
    }

    @Test void longDownstreamPathsArePreservedWhenTheCurrentMachineIsReassigned() {
        var plan = order(step(0, first, 12), step(1, second, Integer.MAX_VALUE, 0),
                step(2, first, Integer.MAX_VALUE, 1));
        assertEquals(Integer.MAX_VALUE, plan.getCriticalPathTicks(0));
        assertEquals(2L * Integer.MAX_VALUE + 1, plan.criticalPathTicks(0, 1));
        assertEquals(Long.MAX_VALUE, plan.criticalPathTicks(0, Long.MAX_VALUE));
    }
}
