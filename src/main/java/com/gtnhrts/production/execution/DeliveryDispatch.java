package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.scheduling.policy.FetchCapacityPolicy;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.scheduling.DecisionTrace;
import com.gtnhrts.production.scheduling.DispatchIntent;
import com.gtnhrts.production.scheduling.SchedulingSnapshot;
import com.gtnhrts.production.scheduling.SchedulingSnapshot.PendingStageView;
import com.gtnhrts.production.scheduling.SchedulingSnapshot.RunningMachineView;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.Map;
import java.util.function.BiPredicate;

import static com.gtnhrts.production.execution.WorkshopTiming.Role.*;

/** Compare two trips only when both batches really feed the same available downstream machine. */
final class DeliveryDispatch {
    private DeliveryDispatch() {}

    /** The time for the second batch and its downstream tail is common to both choices. */
    record Routes(long together, long separate) {
        boolean waitHere() { return together <= separate + 8; }
    }

    static Routes compare(long remaining, long fetchAndLoad, long returnWalk, long collect, long deliver,
                          long process) {
        long together = remaining + collect + fetchAndLoad + process;
        long separate = Math.max(fetchAndLoad + process,
                Math.max(remaining, fetchAndLoad + returnWalk) + collect + deliver);
        return new Routes(together, separate);
    }

    /** A transport hint only. Never rewrite the plan, reservations or the two receipts. */
    record Pair(PlannedStage ready, PlannedStage following) {
        PlannedStage partner(int index) {
            return index == ready.stageIndex ? following : index == following.stageIndex ? ready : null;
        }

        Map<ItemKey, Integer> pickup(PlannedStage current, Map<ItemKey, Integer> single,
                                     Map<ItemKey, Integer> carried, Map<ItemKey, Integer> available,
                                     TripCapacity capacity, int freeSlots) {
            PlannedStage other = partner(current.stageIndex);
            if (other == null || !single.equals(current.consumedInputs) || !sameLoad(other, current)) return single;
            var key = single.keySet().iterator().next();
            long both = (long) single.get(key) + other.consumedInputs.get(key);
            if (both > available.getOrDefault(key, 0) || both <= carried.getOrDefault(key, 0)) return single;
            var trial = capacity.copy();
            trial.expect(current, current.batches, null);
            trial.expect(other, other.batches, null);
            trial.add(key, both - carried.getOrDefault(key, 0));
            if (trial.needsCarriers() || trial.slots(null) > freeSlots - FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH)
                return single;
            return Map.of(key, (int) both);
        }
    }

    static DispatchIntent reconsider(SchedulingSnapshot snapshot, DispatchIntent proposal,
                                     BiPredicate<RunningMachineView, Pair> canCombine) {
        if (snapshot.runningMachines().isEmpty() || snapshot.pauseNewDispatches()
                || snapshot.stickyFetchStageIndex() >= 0 || snapshot.cellBootstrapPending()
                || snapshot.readySmelteryTopUpStageIndex() >= 0 || snapshot.queue().hasOtherWork()
                || snapshot.playerFeet() == null) return proposal;
        int index;
        BlockPos3 storage = null;
        if (proposal instanceof DispatchIntent.VisitMachine visit && visit.mode() == DispatchIntent.VisitMode.LOAD) {
            index = visit.stageIndex();
        } else if (proposal instanceof DispatchIntent.FetchSupplies fetch && !fetch.prepareAhead()) {
            index = fetch.primaryStageIndex();
            storage = fetch.storagePos();
        } else return proposal;

        PendingStageView consumer = null;
        for (var pending : snapshot.pendingStages()) {
            if (pending.stageIndex() == index) consumer = pending;
        }
        if (consumer == null || !available(consumer) || consumer.essential() || consumer.freeStation() == null
                || !simpleInput(consumer.stage()) || consumer.parallelCount() > 1) return proposal;
        for (var pending : snapshot.pendingStages()) {
            if (pending.stageIndex() != index && available(pending)
                    && !sameLoad(pending.stage(), consumer.stage())) return proposal;
        }
        RunningMachineView next = null;
        var input = consumer.stage().consumedInputs.keySet().iterator().next();
        for (var run : snapshot.runningMachines()) {
            if (run.prioritizeOutputRelease() || run.readyForVisit() || run.readyToCollectNow()
                    || run.willSaturateOutputSlot() || run.refillWaveDue() || run.retryingProbe()) return proposal;
            if (run.needsTopUp() || run.complete() || run.collectPos() == null || run.station() == null
                    || !run.stage().recipe.primaryOutput.equals(input) || run.collectedOutput() > 0
                    || run.stage().recipe.outputChance != 10000
                    || run.distanceFrom(snapshot.playerFeet()) > 5.5) continue;
            if (next == null || run.estimatedFinishTick() < next.estimatedFinishTick()) next = run;
        }
        if (next == null) return proposal;
        var following = followingLoad(snapshot, next, consumer.stage());
        if (following == null) return proposal;
        long remaining = next.estimatedFinishTick() - snapshot.jobTick();
        if (next.activeControllers() == 0) {
            // A falling edge schedules an inspection after the normal synchronization delay.
            remaining = next.nextCheckTick() - snapshot.jobTick();
            if (remaining > 5) return proposal;
        }
        if (remaining <= 0) return proposal;
        var here = snapshot.playerFeet();
        var pickup = next.collectPos();
        var station = consumer.freeStation();
        var load = station.inputBuses.isEmpty() ? station.pos : station.inputBuses.get(0);
        if (load == null || pickup.equals(load)) return proposal;
        long service = WorkshopTiming.service(LOAD, load);
        long outward = service + WorkshopTiming.walk(here, load, LOAD);
        if (!consumer.inputsInBag()) {
            if (storage == null || WorldStation.isZeroWalkVirtualStorage(storage)) {
                outward += WorkshopTiming.service(FETCH, storage);
            } else {
                outward = WorkshopTiming.walk(here, storage, FETCH) + WorkshopTiming.service(FETCH, storage)
                        + WorkshopTiming.walk(storage, load, LOAD) + service;
            }
        }
        var routes = compare(remaining, outward, WorkshopTiming.walk(load, pickup, COLLECT),
                WorkshopTiming.service(COLLECT, pickup), WorkshopTiming.walk(pickup, load, LOAD) + service,
                consumer.estimatedDurationTicks());
        if (!routes.waitHere() || !canCombine.test(next, new Pair(consumer.stage(), following))) return proposal;
        long wake = snapshot.jobTick() + Math.min(5, remaining);
        for (var run : snapshot.runningMachines()) {
            if (run.nextCheckTick() > snapshot.jobTick()) wake = Math.min(wake, run.nextCheckTick());
        }
        var trace = DecisionTrace.builder().choice(index, "DELIVERY_TIME",
                "together=" + routes.together() + " separate=" + routes.separate())
                .select(next.stageIndex(), "BATCH_WAIT").build("");
        return new DispatchIntent.WaitIdle(wake, pickup, "BATCH_WAIT", trace);
    }

    private static boolean available(PendingStageView pending) {
        return pending.dependenciesComplete() && !pending.blockedByPowerOrTool() && pending.inputsPhysicallyAvailable()
                && (pending.freeStation() != null || pending.stage().station == null);
    }

    static boolean simpleInput(PlannedStage stage) {
        return stage.recipe.kind == RecipeStep.Kind.GT_MACHINE && stage.consumedInputs.size() == 1
                && stage.requiredTools.isEmpty() && stage.recipe.extraOutputs.isEmpty()
                && stage.recipe.outputChance == 10000 && !stage.recipe.hasChancedInputs()
                && !stage.recipe.producesFluid() && stage.recipe.inventoryOnlyContainer() == null
                && stage.recipe.supplied().isEmpty() && stage.recipe.controllerItems().isEmpty()
                && !stage.consumedInputs.keySet().iterator().next().isFluid();
    }

    static boolean sameLoad(PlannedStage a, PlannedStage b) {
        return java.util.Objects.equals(a.recipe.recipeId, b.recipe.recipeId)
                && a.recipe.primaryOutput.equals(b.recipe.primaryOutput)
                && a.consumedInputs.keySet().equals(b.consumedInputs.keySet()) && simpleInput(a)
                && a.station != null && b.station != null && a.station.pos.equals(b.station.pos);
    }

    private static PlannedStage followingLoad(SchedulingSnapshot snapshot, RunningMachineView run, PlannedStage consumer) {
        for (var stage : snapshot.plan().stages) {
            if (stage.dependsOn.contains(run.stageIndex()) && sameLoad(stage, consumer)
                    && stage.dependsOn.stream().allMatch(i -> i == run.stageIndex()
                    || snapshot.completedStageIndices().contains(i))) return stage;
        }
        return null;
    }
}
