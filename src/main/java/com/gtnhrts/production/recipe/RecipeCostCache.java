package com.gtnhrts.production.recipe;

import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.function.Supplier;

/** One current world and at most one queued replacement. No graph work under the publication lock. */
final class RecipeCostCache {
    record Key(long recipeSourceVersion, String stationCapabilitySignature) {}

    private static final ScheduledThreadPoolExecutor WORKER = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = Executors.defaultThreadFactory().newThread(task);
        thread.setName("GTNH RTS recipe prices");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    static { WORKER.setRemoveOnCancelPolicy(true); }

    private long generation;
    private Key requested;
    private Future<?> task;
    private RecipeCostGraph ready;

    synchronized RecipeCostGraph request(Key key, Supplier<RecipeCostGraph> build) {
        if (key.equals(requested)) return ready;
        clear();
        requested = key;
        long current = generation;
        task = WORKER.submit(() -> {
            try {
                var result = build.get();
                synchronized (this) {
                    // The same capabilities may recur in another world.
                    if (generation == current) ready = result;
                }
            } catch (CancellationException ignored) {
                // Superseded by a different world, index or station set.
            } catch (RuntimeException | LinkageError failure) {
                com.gtnhrts.GtnhRtsMod.LOG.warn("Recipe price graph unavailable, retaining route heuristics", failure);
            }
        });
        return null;
    }

    synchronized void clear() {
        generation++;
        requested = null;
        ready = null;
        if (task != null) task.cancel(true);
        task = null;
    }
}
