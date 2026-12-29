package com.gtnhrts.client.lifecycle;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.RecipeTreeSelection;
import com.gtnhrts.production.execution.JobRecoveryManager;

import cpw.mods.fml.common.Loader;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.api.ui.BeesUiApi;
import com.gtnhrts.api.ui.CropsUiApi;
import com.gtnhrts.api.ui.OreSimUiApi;
import com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintPanel;
import com.gtnhrts.building.topdown.common.persist.RtsClientUiStateStore;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import com.gtnhrts.compat.nei.NeiFavoriteRecipes;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.features.mining.MiningManager;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageCacheStore;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import net.minecraft.client.Minecraft;

import java.util.ArrayDeque;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 统一的纯客户端静默预热与按帧预算分片（tick-slice）协调器。
 *
 * <p>通过以下机制彻底消除全部 10 个路由页面及 3D 建造器首次打开时的界面卡顿：
 * <ul>
 *   <li>在进入世界约 1 秒后，使用单一低优先级守护工作线程（{@code gtnhrts-warmup-worker}）
 *       后台预热只读注册表、磁盘索引以及纯数学计算的 OreSim/石油快照；</li>
 *   <li>将依赖世界/区块的任务（规划器反射句柄预热、初始工作站区块扫描）严格限制在
 *       Minecraft 客户端主线程上、以每 tick {@code <= 1.5ms} 的时间预算增量执行；</li>
 *   <li>提供带键值去重的 {@link #runAsync(String, Runnable)}，使任何早期按需 UI 查询均可非阻塞立即返回，
 *       同时立即调度后台填充。</li>
 * </ul>
 * 严禁在后台线程调用 OpenGL 或修改 Minecraft 世界/区块状态。</p>
 */
public final class ClientWarmupManager {
    private static final ClientWarmupManager INSTANCE = new ClientWarmupManager();
    private final AtomicBoolean recipeReloadPending = new AtomicBoolean();

    /** 进入世界后等待约 1.0 秒（20 个客户端 tick），让区块渲染与登录数据包先稳定下来。 */
    static final int INITIAL_DELAY_TICKS = 20;
    /** 主线程增量预热任务的单 tick 严格挂钟时间预算（1.5 ms）。 */
    public static final long MAIN_THREAD_TICK_BUDGET_NANOS = 1_500_000L;

    /**
     * 纯 Java 主线程增量任务单元（零 Minecraft 运行时依赖，支持无头 JUnit 单元测试）。
     */
    public interface MainThreadSliceTask {
        /** 输出到 {@code [GTNH-RTS][Perf]} 日志中的诊断任务名称。 */
        String name();

        /**
         * 推进任务执行，直至任务完成或到达截止时间 {@code System.nanoTime() >= deadlineNanos}。
         *
         * @return 任务彻底完成时返回 {@code true}；需在下一客户端 tick 继续执行时返回 {@code false}。
         */
        boolean step(long deadlineNanos);
    }

    /**
     * 纯 Java 实现的 FIFO 时间分片任务队列，严格执行每 tick 纳秒级时间预算。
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
         * 在给定的 {@code budgetNanos} 时间预算内执行队列任务，返回本 tick 内完成的任务数量。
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
     * 支持按键去重与会话代次（generation）取消机制的纯 Java 单线程守护执行器。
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

        /** 提交按 {@code key} 去重的全局后台任务；若为新提交则返回 {@code true}。 */
        public boolean submit(final String key, final Runnable work) {
            return submitForGeneration(key, -1, work);
        }

        /**
         * 提交绑定到指定会话代次 {@code expectedGeneration}（{@code < 0} 表示全局任务、永不过期）的后台任务。
         * 若为新提交则返回 {@code true}；若相同 key 的任务已在排队或执行中则返回 {@code false}。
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
    private String treeWorldKey;
    private int ticksInWorld = 0;
    private boolean worldWarmupQueued = false;
    private long lastWarmedOreSeed = Long.MIN_VALUE;
    private int lastWarmedOreDim = Integer.MIN_VALUE;
    private boolean lastWarmedHasSeed = false;

    private ClientWarmupManager() {}

    public static ClientWarmupManager get() {
        return INSTANCE;
    }

    @SubscribeEvent
    public void onServerConnection(FMLNetworkEvent.ClientConnectedToServerEvent event) {
        ServerUtilitiesClaims.newConnection();
        RecipeTreeSelection.newSession();
        recipeReloadPending.set(true);
    }

    public void registerRecipeReloadListener() {
        if (!Loader.isModLoaded("MineTweaker3")) return;
        try {
            // 可选模组：等客户端脚本全部应用完再丢弃旧配方表。
            Class<?> api = Class.forName("minetweaker.MineTweakerImplementationAPI");
            Class<?> handler = Class.forName("minetweaker.util.IEventHandler");
            Object listener = MethodHandleProxies.asInterfaceInstance(handler,
                    MethodHandles.lookup().findVirtual(ClientWarmupManager.class, "onRecipesReloaded",
                            MethodType.methodType(void.class, Object.class)).bindTo(this));
            api.getMethod("onPostReload", handler).invoke(null, listener);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            GtnhRtsMod.LOG.warn("Could not listen for CraftTweaker recipe reloads", e);
        }
    }

    private void onRecipesReloaded(Object event) {
        recipeReloadPending.set(true);
    }

    /** 向 {@code gtnhrts-warmup-worker} 提交去重后的全局后台预热任务。 */
    public static boolean runAsync(String key, Runnable work) {
        return INSTANCE.asyncRunner.submit(key, work);
    }

    /** 提交去重后的世界级后台任务；若世界发生切换则自动干净中止。 */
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

    /** 打印带线程名与耗时毫秒数的标准化 {@code [GTNH-RTS][Perf]} 性能日志。 */
    public static void logPerf(String task, long elapsedMs, String detail) {
        String thread = Thread.currentThread().getName();
        if (detail == null || detail.isEmpty()) {
            GtnhRtsMod.LOG.info("[GTNH-RTS][Perf] warmup task={} thread={} elapsedMs={}", task, thread, elapsedMs);
        } else {
            GtnhRtsMod.LOG.info("[GTNH-RTS][Perf] warmup task={} thread={} elapsedMs={} {}", task, thread, elapsedMs, detail);
        }
    }

    public boolean isStationScanPending() {
        return mainQueue.queuedNames.containsKey("station_initial_scan");
    }

    public void requestStationScan(Minecraft mc) {
        mainQueue.enqueueIfAbsent(StationRegistry.get().createIncrementalScanTask(mc));
    }

    private QuestRecipeReader questRecipes;

    private void resetQuestRecipes() {
        if (questRecipes != null) questRecipes.reset();
    }

    public void onWorldUnload() {
        InGameRecipeSource.get().clearCostGraph();
        RecipeTreeSelection.newSession();
        treeWorldKey = null;
        ServerUtilitiesClaims.reset();
        resetQuestRecipes();
        NeiFavoriteRecipes.reset();
        CraftingUiApi.get().clearRecipeChoiceCache();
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
        JobRecoveryManager.get().clearMemoryCache();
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

        if (recipeReloadPending.getAndSet(false)) {
            NeiFavoriteRecipes.reset();
            resetQuestRecipes();
            CraftingUiApi.get().clearRecipeChoiceCache();
            InGameRecipeSource.get().clearCache();
            InGameRecipeSource.get().triggerAsyncWarmup();
        }

        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        String worldKey = StorageCacheStore.resolveCurrentWorldKey(mc);
        // Keep player choices through dimension changes and recipe reloads, never through a world switch.
        if (treeWorldKey != null && !treeWorldKey.equals(worldKey)) RecipeTreeSelection.newSession();
        treeWorldKey = worldKey;
        String worldDimKey = worldKey + "#d" + dim;
        if (!inWorld || !worldDimKey.equals(activeWorldDimKey)) {
            InGameRecipeSource.get().clearCostGraph();
            StorageAccessConfig.get().ensureLoadedFor(worldKey, dim);
            ServerUtilitiesClaims.reset();
            if (inWorld) {
                mainQueue.clear();
                asyncRunner.advanceGeneration();
                OreSimUiApi.get().invalidateCaches();
                CropsUiApi.get().invalidatePreviewCache();
                GtnhPlannerCompat.invalidateCache();
                JobRecoveryManager.get().clearMemoryCache();
            }
            inWorld = true;
            activeWorldDimKey = worldDimKey;
            resetQuestRecipes();
            ticksInWorld = 0;
            worldWarmupQueued = false;
            lastWarmedHasSeed = false;
            lastWarmedOreSeed = Long.MIN_VALUE;
            lastWarmedOreDim = Integer.MIN_VALUE;
        }

        ServerUtilitiesClaims.tick(mc);
        NeiFavoriteRecipes.tick();
        if (ticksInWorld == 0 && questRecipes == null && Loader.isModLoaded("betterquesting")) {
            questRecipes = new QuestRecipeReader();
            questRecipes.reset();
        }
        if (questRecipes != null) questRecipes.tick(mc.thePlayer, ticksInWorld);
        ticksInWorld++;

        if (ticksInWorld >= INITIAL_DELAY_TICKS) {
            if (globalWarmupQueued.compareAndSet(false, true)) {
                enqueueGlobalBackgroundWarmups();
            }
            if (!worldWarmupQueued) {
                worldWarmupQueued = true;
                enqueueWorldWarmups(mc);
            }
            // 若 OreSim 种子已就绪（或通过 SeedCracker/手动输入发生了变更），则在后台预热 24 区块矿脉与石油数据
            MiningManager oreMgr = MiningManager.get();
            if (oreMgr.hasSeed() && Loader.isModLoaded("gregtech")) {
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
        CraftingUiApi.get().tickQueuePreview(mc);
    }

    private void enqueueGlobalBackgroundWarmups() {
        // 1. 3D 建造器二进制 UI 状态（.rtsd）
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

        // 2. 本地蓝图库（磁盘目录遍历 + NBT/schematic 解析 + 默认旋转朝向）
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

        // 3. Tinkers' Construct 工具、材料、模具、部件加工台及冶炼炉/浇铸配方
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

        // 4. CropsNH 179+ 种作物与杂交突变图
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

        // 5. Forestry/ExtraBees/MagicBees/GTNH 439+ 种蜜蜂与基因突变图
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

        // 6. 完整 GTNH 配方图 + 预归一化搜索索引 + Chisel 凿子雕琢分组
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
        // 1. 主线程单步预热规划器反射句柄与初始快照（严禁在非主线程触碰规划器图结构）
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

        // 2. 主线程按帧预算（<=1.5ms/tick）增量扫描工作站 -> 完成后自动触发后台 ReachabilityMap 可达性图预热！
        requestStationScan(mc);
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
