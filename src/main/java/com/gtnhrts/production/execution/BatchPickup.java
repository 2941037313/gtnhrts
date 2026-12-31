package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.Collection;

import static com.gtnhrts.production.execution.WorkshopTiming.Role.COLLECT;
import static com.gtnhrts.production.execution.WorkshopTiming.Role.LOAD;

/** 只改变出发时机。预计完成、仓口现货和背包实收是三笔不同的数。 */
final class BatchPickup {
    private long anchor = -1, due = -1;
    private int capacity, period, fed, received;
    private long first, dry, next, done;
    private int width;
    private long sampledAt, cycleDue, completedAtSample;
    private int progress;
    private boolean retry;
    private String reason;

    String reason() { return due >= 0 ? reason : null; }

    boolean tracking() { return anchor >= 0; }

    long due() { return due; }

    void visit(ActiveMachineRun run, long tick) {
        long previous = due;
        due = dry = -1;
        if (!run.loadedOnce || run.assignedStation == null || run.isSteamProcess()
                || !run.checksMachineOutput() && !run.usesMachineIo()) {
            anchor = -1;
            return;
        }
        int loaded = run.fullyFedBatches();
        // 补料不重置正在加工的一炉。按时查过仍为空时，留一炉时间再看。
        retry = loaded == fed && received == run.collectedOutput && previous >= 0 && previous <= tick;
        if (anchor < 0 || received != run.collectedOutput || loaded < fed
                || fed <= received / Math.max(1, run.primaryPerBatch())) {
            anchor = tick;
            period = Math.max(1, WorldStation.estimateDurationTicksOn(run.assignedStation, run.stage.recipe, 1));
        } else if (retry) {
            anchor = tick;
        }
        fed = loaded;
        received = run.collectedOutput;
        sampledAt = System.currentTimeMillis();
        cycleDue = -1;
        progress = -1;
        capacity = waveCapacity(run.stage.recipe, Math.max(1, run.primaryPerBatch()));
    }

    static int waveCapacity(RecipeStep recipe, int count) {
        int batches = capacity(recipe.primaryOutput, count);
        for (var extra : recipe.extraOutputs)
            if (extra.item != null && extra.count > 0) batches = Math.min(batches, capacity(extra.item, extra.count));
        return Math.max(1, batches);
    }

    private static int capacity(ItemKey key, int count) {
        // 没有仓容信息时，以一个物品堆或常用的 16 桶作为一次搬运的上限。
        return Math.max(1, (key.isFluid() ? 16000 : ProductionPlanner.estimateMaxStackSize(key)) / count);
    }

    /** 先用各台机器自己的读数校时，再由生产者查看下游还够做多久。 */
    void sample(ActiveMachineRun run, long tick, long now) {
        due = dry = -1;
        if (anchor < 0 || !run.loadedOnce || run.isComplete() || run.checkingOldOutputs
                || run.oldBatchWake > 0 || run.outputBlockedByInventory
                || run.interruptedTransfer != null || run.outputDrainReceipt != null || run.waitingForCellsVisits > 0
                || run.chancedShortfall || run.needsResupply()) return;
        var sample = run.reading();
        if (sample != null && sample.current().observedMs() < sampledAt) sample = null;
        if (sample != null && (sample.conflict() || sample.current().interrupted() || sample.stalled())) return;
        if (run.observedActiveControllers() == 0 && !run.progressing()) return;
        int per = Math.max(1, run.primaryPerBatch());
        int remaining = run.uncollectedFedOutput();
        if (remaining <= 0) return;
        width = Math.max(1, run.observedActiveControllers());
        int visible = run.visibleOutput(now);
        long rounds = (remaining + (long) per - 1) / per;
        long target = retry ? 1 : Math.min(rounds, capacity);
        boolean clock = false;
        if (sample != null) {
            var reading = sample.current();
            var work = reading.work();
            if (Boolean.FALSE.equals(work.active()) && !sample.progressing(now)) return;
            long produced = 0;
            for (var item : reading.expected())
                if (run.stage.recipe.primaryOutput.equals(item.key())) produced += item.amount();
            // 同一机器可能已切到别的配方，不能沿用它的并行数和计时。
            if (produced == 0 && !reading.expected().isEmpty()) return;
            if (produced > 0 && produced <= Integer.MAX_VALUE && produced % per == 0)
                width = Math.max(width, (int) (produced / per));
            if (work.total() != null && work.progress() != null && work.progress() >= 0 && work.progress() < work.total()) {
                period = work.total();
                if (cycleDue < 0 || reading.observedMs() > sampledAt) {
                    // 进度尚未归零时，即便按配方时间已到，也不能催收尚在加工的第一炉。
                    long elapsed = Math.max(0, tick - anchor - work.progress());
                    if (progress < 0) completedAtSample = elapsed / period;
                    else if (work.progress() < progress) completedAtSample++;
                    completedAtSample = Math.max(completedAtSample, elapsed / period);
                    progress = work.progress();
                    long eta = sample.remainingTicks(now);
                    if (eta < 0) eta = Math.max(0, period - work.progress() - (now - reading.observedMs()) / 50);
                    cycleDue = tick + eta;
                    sampledAt = reading.observedMs();
                }
                clock = true;
            }
            for (var item : reading.outputs()) {
                if (item.capacity() != null && item.amount() >= item.capacity()) target = 0;
            }
        }
        // 仓口有实物时以它校时。读数缺失不等于空仓，也不因每帧重读而延后出发。
        long cycles = clock ? completedAtSample : Math.max(0L, tick - anchor) / period;
        done = visible > 0 ? visible / per : cycles * width;
        next = clock ? cycleDue : anchor + (1 + done / width) * period;
        first = done > 0 || visible > 0 ? tick : Math.min(next, anchor + 2L * period);
        dry = finish(rounds, done, tick);
        due = finish(target, done, tick);
        reason = retry ? "RECHECK" : target < rounds ? "OUTPUT_SPACE" : "FED_BATCH";
        // 并联中有一台先停，不能只按还亮着的机器估算整组。
        if (run.controllerCount() > 1 && run.observedActiveControllers() < run.controllerCount())
            earlier(run.lastVisitTick + 300, "PARTIAL_STOP");
    }

    private void earlier(long tick, String why) {
        if (tick >= due) return;
        due = tick;
        reason = why;
    }

    private long finish(long target, long done, long tick) {
        if (target <= done) return tick;
        long eta = next + (target - done - 1) / width * period;
        // 一个仓口的数量长期不变（例如漏斗在抽走）也不能无限推迟复核。
        return Math.min(eta, anchor + ((target - 1) / width + 2) * period);
    }

    private long remainingUntil(ItemKey product, ActiveMachineRun run, long now) {
        int stock = run.visibleInput(product, now);
        int total = run.stage.consumedInputs.getOrDefault(product, 0);
        if (stock <= 0 || total <= 0) return dry;
        // 输入槽的余料不含正在加工的一炉。只用正读数提前补料，不写入投料账。
        long queued = (long) stock * run.stage.batches / total;
        long cycles = (queued + width - 1) / width;
        return Math.min(dry, next + Math.min(cycles, run.stage.batches) * period);
    }

    void supply(ActiveMachineRun producer, Collection<ActiveMachineRun> runs, BlockPos3 feet, long tick) {
        if (due <= tick || producer.assignedStation == null) return;
        var product = producer.stage.recipe.primaryOutput;
        for (var consumer : runs) {
            if (consumer == producer || consumer.assignedStation == null || consumer.isComplete()) continue;
            var needs = product.isFluid() ? consumer.remainingFluidsToLoad : consumer.remainingItemsToLoad;
            if (needs.getOrDefault(product, 0) <= 0) continue;
            var buffer = consumer.pickup;
            long lead = trip(feet, producer.assignedStation.pos, consumer.assignedStation.pos);
            // 料够做十轮就等到约最后一轮。路更长时提早走，绝不早于上游第一炉。
            long leave = buffer.dry < 0 ? tick
                    : buffer.remainingUntil(product, consumer, System.currentTimeMillis()) - Math.max(buffer.period, lead);
            earlier(Math.max(first, leave), "DOWNSTREAM");
        }
    }

    long readyAt(ActiveMachineRun source, int quantity, long tick) {
        if (source.collectedOutput >= quantity) return tick;
        if (due < 0) return Long.MAX_VALUE;
        long left = quantity - source.collectedOutput;
        if (left > source.uncollectedFedOutput()) return Long.MAX_VALUE;
        long batches = 1 + (left - 1) / Math.max(1, source.primaryPerBatch());
        return finish(batches, done, tick);
    }

    void delivery(ActiveMachineRun source, PlannedStage dest, long ready,
                  Collection<ActiveMachineRun> runs, BlockPos3 feet, long tick) {
        if (ready >= due) return;
        long leave = tick;
        for (var other : runs) {
            if (other == source || other.assignedStation == null || other.isComplete()
                    || !dest.station.pos.equals(other.assignedStation.pos)) continue;
            var buffer = other.pickup;
            if (buffer.dry < 0) continue;
            long lead = trip(feet, source.assignedStation.pos, dest.station.pos);
            leave = Math.max(leave, buffer.dry - Math.max(buffer.period, lead));
        }
        earlier(Math.max(ready, leave), "DELIVERY");
    }

    static long trip(BlockPos3 feet, BlockPos3 from, BlockPos3 to) {
        return WorkshopTiming.walk(feet, from, COLLECT) + WorkshopTiming.service(COLLECT, from)
                + WorkshopTiming.walk(from, to, LOAD) + WorkshopTiming.service(LOAD, to);
    }
}
