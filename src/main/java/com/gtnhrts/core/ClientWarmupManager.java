package com.gtnhrts.core;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.api.ui.BeesUiApi;
import com.gtnhrts.api.ui.CropsUiApi;
import com.gtnhrts.api.ui.OreSimUiApi;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.oresim.GtnhOreSimulator;
import com.gtnhrts.oresim.OreSimManager;
import com.gtnhrts.recipe.InGameRecipeSource;
import com.gtnhrts.tinkers.TinkersRecipeBridge;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageCacheStore;
import com.rtsbuilding.rtsbuilding.client.screen.blueprint.BlueprintPanel;
import com.rtsbuilding.rtsbuilding.common.persist.RtsClientUiStateStore;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unified pure-client silent warmup &amp; budgeted tick-slice coordinator.
 *
 * <p>Eliminates first-open UI stalls across all 10 routes and 3D Builder by:
 * <ul>
 *   <li>Pre-warming read-only registries, disk indexes, and pure-math OreSim/Oil snapshots on a single
 *       low-priority daemon worker ({@code gtnhrts-warmup-worker}) starting ~1s after world join;</li>
 *   <li>Running world/chunk-dependent tasks (Planner reflection handle warmup, initial station chunk scan)
 *       exclusively on the Minecraft client thread inside a strict {@code <= 1.5ms/tick} time budget;</li>
 *   <li>Exposing deduplicated {@link #runAsync(String, Runnable)} so any early on-demand UI query returns
 *       non-blockingly while scheduling background population immediately.</li>
 * </ul>
 * Never calls OpenGL or mutates Minecraft World/Chunk state from background threads.</p>
 */
public final class ClientWarmupManager {
    private static final ClientWarmupManager INSTANCE = new ClientWarmupManager();

    /** Wait ~1.0s (20 client ticks) after joining a world so chunk rendering &amp; login packets settle first. */
    static final int INITIAL_DELAY_TICKS = 20;
    /** Strict per-tick wall-clock budget for main-thread incremental warmup work (1.5 ms). */
    public static final long MAIN_THREAD_TICK_BUDGET_NANOS = 1_500_000L;

    /**
     * Pure-Java incremental main-thread task unit (zero Minecraft runtime dependency for headless JUnit tests).
     */
    public interface MainThreadSliceTask {
        /** Diagnostic task name printed in {@code [GTNH-RTS][Perf]} logs. */
        String name();

        /**
         * Advances work until either finished or {@code System.nanoTime() >= deadlineNanos}.
         *
         * @return {@code true} when completely finished, {@code false} to resume on the next client tick.
         */
        boolean step(long deadlineNanos);
    }

    /**
     * Pure-Java FIFO time-sliced task queue enforcing a strict per-tick nanosecond budget.
     */
    public static final class BudgetedMainThreadQueue {
        private final Deque<MainThreadSliceTask> queue = new ArrayDeque<>();
        private final ConcurrentHashMap<String, Boolean> queuedNames = new ConcurrentHashMap<>();

        public synchronized boolean enqueueIfAbsent(MainThreadSliceTask task) {
            if (task == null || task.name() == null) return false;
            if (queuedNames.putIfAbsent(task.name(), Boolean.TRUE) != null) {
                return false;
            }
            queue.addLast(task);
            return true;
        }

        public synchronized void clear() {
            queue.clear();
            queuedNames.clear();
        }

        public synchronized boolean isEmpty() {
            return queue.isEmpty();
        }

        public synchronized int size() {
            return queue.size();
        }

        /**
         * Executes queued tasks within {@code budgetNanos}. Returns the number of tasks completed in this tick.
         */
        public int runTickSlice(long budgetNanos) {
            long effectiveBudget = Math.max(100_000L, budgetNanos);
            long deadline = System.nanoTime() + effectiveBudget;
            int completed = 0;
            while (true) {
                MainThreadSliceTask head;
                synchronized (this) {
                    head = queue.peekFirst();
                }
                if (head == null) {
                    break;
                }
                boolean done;
                try {
                    done = head.step(deadline);
                } catch (Throwable t) {
                    done = true;
                }
                if (done) {
                    synchronized (this) {
                        MainThreadSliceTask polled = queue.pollFirst();
                        if (polled != null) {
                            queuedNames.remove(polled.name());
                        }
                    }
                    completed++;
                } else {
                    break;
                }
                if (System.nanoTime() >= deadline) {
                    break;
                }
            }
            return completed;
        }
    }

    /**
     * Pure-Java single-thread daemon runner with key deduplication and session-generation cancellation.
     */
    public static final class DeduplicatedAsyncRunner {
        private final ExecutorService executor;
        private final ConcurrentHashMap<String, Boolean> activeKeys = new ConcurrentHashMap<>();
        private final AtomicInteger generation = new AtomicInteger(1);

        public DeduplicatedAsyncRunner(final String threadName) {
            this.executor = Executors.newSingleThreadExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, threadName);
                    t.setDaemon(true);
                    t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
                    return t;
                }
            });
        }

        public int currentGeneration() {
            return generation.get();
        }

        public int advanceGeneration() {
            return generation.incrementAndGet();
        }

        public boolean isInFlight(String key) {
            return key != null && activeKeys.containsKey(key);
        }

        /** Submits a global task deduplicated by {@code key}. Returns {@code true} if newly submitted. */
        public boolean submit(final String key, final Runnable work) {
            return submitForGeneration(key, -1, work);
        }

        /**
         * Submits a task tied to {@code expectedGeneration} ({@code < 0} means global/never stale).
         * Returns {@code true} if newly submitted, {@code false} if an identical key is already in-flight.
         */
        public boolean submitForGeneration(final String key, final int expectedGeneration, final Runnable work) {
            if (key == null || key.isEmpty() || work == null) return false;
            if (activeKeys.putIfAbsent(key, Boolean.TRUE) != null) {
                return false;
            }
            try {
                executor.submit(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (expectedGeneration >= 0 && expectedGeneration != generation.get()) {
                                return;
                            }
                            work.run();
                        } finally {
                            activeKeys.remove(key);
                        }
                    }
                });
                return true;
            } catch (RuntimeException ex) {
                activeKeys.remove(key);
                return false;
            }
        }

        public void shutdownNow() {
            generation.incrementAndGet();
            activeKeys.clear();
            executor.shutdownNow();
        }
    }

    private final DeduplicatedAsyncRunner asyncRunner = new DeduplicatedAsyncRunner("gtnhrts-warmup-worker");
    private final BudgetedMainThreadQueue mainQueue = new BudgetedMainThreadQueue();

    private final AtomicBoolean globalWarmupQueued = new AtomicBoolean(false);
    private boolean inWorld = false;
    private String activeWorldDimKey = "";
    private int ticksInWorld = 0;
    private boolean worldWarmupQueued = false;
    private long lastWarmedOreSeed = Long.MIN_VALUE;
    private int lastWarmedOreDim = Integer.MIN_VALUE;
    private boolean lastWarmedHasSeed = false;

    private ClientWarmupManager() {}

    public static ClientWarmupManager get() {
        return INSTANCE;
    }

    /** Submits a deduplicated global background task on {@code gtnhrts-warmup-worker}. */
    public static boolean runAsync(String key, Runnable work) {
        return INSTANCE.asyncRunner.submit(key, work);
    }

    /** Submits a deduplicated world-scoped background task that aborts cleanly if the world changes. */
    public static boolean runWorldAsync(String key, Runnable work) {
        int gen = INSTANCE.asyncRunner.currentGeneration();
        return INSTANCE.asyncRunner.submitForGeneration(key, gen, work);
    }

    public static int currentSessionGeneration() {
        return INSTANCE.asyncRunner.currentGeneration();
    }

    public static boolean isTaskRunning(String key) {
        return INSTANCE.asyncRunner.isInFlight(key);
    }

    /** Logs a standardized {@code [GTNH-RTS][Perf]} timing line with thread name and elapsed milliseconds. */
    public static void logPerf(String task, long elapsedMs, String detail) {
        String thread = Thread.currentThread().getName();
        if (detail == null || detail.isEmpty()) {
            GtnhRtsMod.LOG.info("[GTNH-RTS][Perf] warmup task={} thread={} elapsedMs={}", task, thread, elapsedMs);
        } else {
            GtnhRtsMod.LOG.info("[GTNH-RTS][Perf] warmup task={} thread={} elapsedMs={} {}", task, thread, elapsedMs, detail);
        }
    }

    public void onWorldUnload() {
        inWorld = false;
        activeWorldDimKey = "";
        ticksInWorld = 0;
        worldWarmupQueued = false;
        lastWarmedHasSeed = false;
        lastWarmedOreSeed = Long.MIN_VALUE;
        lastWarmedOreDim = Integer.MIN_VALUE;
        mainQueue.clear();
        asyncRunner.advanceGeneration();
        OreSimUiApi.get().invalidateCaches();
        CropsUiApi.get().invalidatePreviewCache();
        GtnhPlannerCompat.invalidateCache();
        com.gtnhrts.execution.JobRecoveryManager.get().clearMemoryCache();
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            if (inWorld) {
                onWorldUnload();
            }
            return;
        }

        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        String worldDimKey = StorageCacheStore.resolveCurrentWorldKey(mc) + "#d" + dim;
        if (!inWorld || !worldDimKey.equals(activeWorldDimKey)) {
            if (inWorld) {
                mainQueue.clear();
                asyncRunner.advanceGeneration();
                OreSimUiApi.get().invalidateCaches();
                CropsUiApi.get().invalidatePreviewCache();
                GtnhPlannerCompat.invalidateCache();
                com.gtnhrts.execution.JobRecoveryManager.get().clearMemoryCache();
            }
            inWorld = true;
            activeWorldDimKey = worldDimKey;
            ticksInWorld = 0;
            worldWarmupQueued = false;
            lastWarmedHasSeed = false;
            lastWarmedOreSeed = Long.MIN_VALUE;
            lastWarmedOreDim = Integer.MIN_VALUE;
        }

        ticksInWorld++;

        if (ticksInWorld >= INITIAL_DELAY_TICKS) {
            if (globalWarmupQueued.compareAndSet(false, true)) {
                enqueueGlobalBackgroundWarmups();
            }
            if (!worldWarmupQueued) {
                worldWarmupQueued = true;
                enqueueWorldWarmups(mc);
            }
            // If OreSim seed became available (or changed via SeedCracker/manual input), warm 24ch veins + oil in background
            OreSimManager oreMgr = OreSimManager.get();
            if (oreMgr.hasSeed()) {
                long seed = oreMgr.getActiveSeed();
                if (!lastWarmedHasSeed || seed != lastWarmedOreSeed || dim != lastWarmedOreDim) {
                    lastWarmedHasSeed = true;
                    lastWarmedOreSeed = seed;
                    lastWarmedOreDim = dim;
                    String dimName = GtnhOreSimulator.getDimensionName(mc.theWorld);
                    OreSimUiApi.get().warmSnapshotsAsync(seed, dim, dimName, mc.thePlayer.posX, mc.thePlayer.posZ);
                }
            }
        }

        if (!mainQueue.isEmpty()) {
            mainQueue.runTickSlice(MAIN_THREAD_TICK_BUDGET_NANOS);
        }
    }

    private void enqueueGlobalBackgroundWarmups() {
        // 1. 3D Builder binary UI state (.rtsd)
        asyncRunner.submit("warmup:rts_ui_state", new Runnable() {
            @Override
            public void run() {
                long t0 = System.nanoTime();
                try {
                    RtsClientUiStateStore.cache().get();
                    logPerf("rts_ui_state", elapsedMs(t0), "loaded=true");
                } catch (Throwable t) {
                    GtnhRtsMod.LOG.debug("[GTNH-RTS][Perf] warmup rts_ui_state skipped: {}", t.toString());
                }
            }
        });

        // 2. Local Blueprint Library (disk traversal + NBT/schematic parse + rotation defaults)
        asyncRunner.submit("warmup:blueprints", new Runnable() {
            @Override
            public void run() {
                long t0 = System.nanoTime();
                try {
                    int count = BlueprintPanel.warmupLibrarySync();
                    logPerf("blueprints", elapsedMs(t0), "count=" + count);
                } catch (Throwable t) {
                    GtnhRtsMod.LOG.debug("[GTNH-RTS][Perf] warmup blueprints skipped: {}", t.toString());
                }
            }
        });

        // 3. Tinkers' Construct tools, materials, stencils, part-builder & smeltery/casting recipes
        asyncRunner.submit("warmup:tinkers", new Runnable() {
            @Override
            public void run() {
                try {
                    TinkersRecipeBridge.ensureIndexed();
                } catch (Throwable t) {
                    GtnhRtsMod.LOG.debug("[GTNH-RTS][Perf] warmup tinkers skipped: {}", t.toString());
                }
            }
        });

        // 4. CropsNH 179+ crops & mutation graph
        asyncRunner.submit("warmup:crops", new Runnable() {
            @Override
            public void run() {
                try {
                    CropsUiApi.get().warmCatalogSync();
                } catch (Throwable t) {
                    GtnhRtsMod.LOG.debug("[GTNH-RTS][Perf] warmup crops skipped: {}", t.toString());
                }
            }
        });

        // 5. Forestry/ExtraBees/MagicBees/GTNH 439+ bee species & mutation graph
        asyncRunner.submit("warmup:bees", new Runnable() {
            @Override
            public void run() {
                try {
                    BeesUiApi.get().warmCatalogSync();
                } catch (Throwable t) {
                    GtnhRtsMod.LOG.debug("[GTNH-RTS][Perf] warmup bees skipped: {}", t.toString());
                }
            }
        });

        // 6. Full GTNH Recipe Graph + pre-normalized search index + Chisel carving groups
        asyncRunner.submit("warmup:recipes", new Runnable() {
            @Override
            public void run() {
                try {
                    InGameRecipeSource.get().warmIndexAndSearchSync();
                } catch (Throwable t) {
                    GtnhRtsMod.LOG.debug("[GTNH-RTS][Perf] warmup recipes skipped: {}", t.toString());
                }
            }
        });
    }

    private void enqueueWorldWarmups(final Minecraft mc) {
        // 1. Main-thread 1-step Planner reflection handle & initial snapshot warmup (never touch Planner graphs off-thread)
        mainQueue.enqueueIfAbsent(new MainThreadSliceTask() {
            @Override
            public String name() {
                return "planner_warmup";
            }

            @Override
            public boolean step(long deadlineNanos) {
                long t0 = System.nanoTime();
                int plans = GtnhPlannerCompat.warmUpOnClientThread();
                logPerf("planner_compat", elapsedMs(t0), "plans=" + plans);
                return true;
            }
        });

        // 2. Main-thread budgeted (<=1.5ms/tick) incremental station scan -> triggers background ReachabilityMap warmup!
        MainThreadSliceTask stationTask = StationRegistry.get().createIncrementalScanTask(mc);
        if (stationTask != null) {
            mainQueue.enqueueIfAbsent(stationTask);
        }
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
