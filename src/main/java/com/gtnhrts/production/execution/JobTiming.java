package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionTimeline;
import com.gtnhrts.world.WorldStation;

import java.util.Arrays;

/** Uses job ticks (frozen while paused). Only observed machine activity advances estimated processing. */
final class JobTiming {
    private final long[] started, finished, working;
    private final int[] receipts, controllers;
    private final WorldStation[] assigned;
    private ProductionPlan cachedPlan;
    private ProductionTimeline cached;
    private long cachedTick;

    JobTiming(int size) {
        started = new long[size];
        finished = new long[size];
        working = new long[size];
        receipts = new int[size];
        controllers = new int[size];
        assigned = new WorldStation[size];
        Arrays.fill(started, -1);
        Arrays.fill(finished, -1);
    }

    void begin(int index, long tick) {
        if (index < 0 || index >= started.length || started[index] >= 0) return;
        started[index] = tick;
        cached = null;
    }

    void finish(int index, long tick, ActiveMachineRun run) {
        // Keep the final receipt even if the last pickup and release occur between two activity samples.
        // Do not call received() here: the recorder already handled the transfer.
        if (run != null && index >= 0 && index < receipts.length && finished[index] < 0)
            receipts[index] = run.checkingOldOutputs ? 0 : Math.max(0, run.collectedOutput);
        finish(index, tick);
    }

    void finish(int index, long tick) {
        if (index < 0 || index >= started.length || finished[index] >= 0) return;
        begin(index, tick);
        finished[index] = tick;
        cached = null;
    }

    void received(int index, int count) {
        if (index < 0 || index >= receipts.length || count <= receipts[index]) return;
        receipts[index] = count;
        ProductionRecorder.observe(r -> r.received(index, count));
        cached = null;
    }

    void observe(int index, long tick, WorldStation station, int active, int parallel, int count) {
        if (index < 0 || index >= started.length || finished[index] >= 0) return;
        begin(index, tick);
        cached = null;
        assigned[index] = station;
        controllers[index] = Math.max(1, parallel);
        working[index] += Math.max(0, active);
        received(index, count);
    }

    int receipts(int index) { return receipts[index]; }

    ProductionTimeline.Observation observation(int i, long tick) {
        if (started[i] < 0) return null;
        boolean done = finished[i] >= 0;
        long elapsed = Math.max(0, (done ? finished[i] : tick) - started[i]);
        return new ProductionTimeline.Observation(done, elapsed, working[i] / Math.max(1, controllers[i]),
                receipts[i], assigned[i], controllers[i]);
    }

    ProductionTimeline snapshot(ProductionPlan plan, long tick) {
        if (cached != null && cachedPlan == plan && cachedTick == tick) return cached;
        cached = new ProductionTimeline(plan, i -> observation(i, tick));
        cachedPlan = plan;
        cachedTick = tick;
        return cached;
    }
}
