package com.rtsforeman.legacy.api.ui;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.client.lifecycle.ClientWarmupManager;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.PreparedPlanPolicy;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.execution.actions.MachineProcessAction;
import com.rtsforeman.legacy.production.recipe.FeasibilitySimulator;
import com.rtsforeman.legacy.production.recipe.GatherableResources;
import com.rtsforeman.legacy.production.recipe.IngredientSpec;
import com.rtsforeman.legacy.production.recipe.InGameRecipeSource;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.RecipeStep;
import com.rtsforeman.legacy.production.recipe.ProductionQueue;
import com.rtsforeman.legacy.production.recipe.QueuePlanCache;
import com.rtsforeman.legacy.production.recipe.SimulationAdoptionPolicy;
import com.rtsforeman.legacy.production.recipe.ToolPolicy;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntityFurnace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/**
 * 自动合成「仿真求解」的 UI 状态机（主动触发；不自动回退，不改变现有预览/重试/历史/pin 流程）。
 *
 * <ul>
 *   <li>{@link #request(ItemKey, int)}：客户端主线程抓取库存/已绑定站点/上下文快照，交给独立后台单线程
 *       {@code gtnhrts-feasibility-worker} 调 {@link FeasibilitySimulator#simulate}；不传 pin/样板/历史。</li>
 *   <li>FEASIBLE 且 {@link FeasibilitySimulator.SimulationResult#replayable()} 时再调
 *       {@link FeasibilitySimulator#replayWitness} 走现有 replay → 真实 stages；失败则不下单。</li>
 *   <li>{@link #order()}：只接受「replay 成功且当前库存/站点/上下文仍新鲜」的结果；经
 *       {@link TaskManager#startQueueEntryWithPreparedPlan} 复用现有队列/执行/恢复链路。</li>
 *   <li>结果保存在本类自己的 volatile 快照里，不写 {@code QueueEntry.lastPlan}、不写诊断条目。</li>
 * </ul>
 */
public final class SimulationUiApi {
    private static final SimulationUiApi INSTANCE = new SimulationUiApi();

    /** 后台仿真预算（独立于现有 120ms 诊断 / 6000ms 主求解预算）。 */
    private static final long SIMULATION_MAX_TIME_MS = 2500L;
    private static final int SIMULATION_MAX_NODES = 30000;

    public enum State { IDLE, RUNNING, READY, CANCELLED, ERROR }

    /** 仿真成功后「回填配方树」的结果（主线程写入，UI toast 读取）。 */
    public enum Adoption { NONE, PENDING, ADOPTED, NO_MATCHING_ENTRY, HAND_PICKED, FAILED }

    /** 只读结果快照；由客户端主线程读取，后台只发布新实例（不原地修改）。 */
    public static final class Snapshot {
        public final long serial;
        public final State state;
        public final int generation;
        public final ItemKey target;
        public final int count;
        public final FeasibilitySimulator.SimulationResult result;
        /** 仅当 FEASIBLE && replayable() 且 replay 成功时为非 null 的真实可执行计划。 */
        public final ProductionPlan plan;
        /** 可下单但 replay 未通过时的提示；否则 null。 */
        public final String replayFailure;
        /** state == ERROR 时的技术错误摘要。 */
        public final String error;
        public final long startedAtMs;
        public final long finishedAtMs;
        /** 本次实际使用的最高电压等级（0=ULV/蒸汽 … 8=UV, 9=UHV）。 */
        public final int maxVoltageTier;
        /** 本次是否使用「自动」（按已绑定站点推断电压等级）。 */
        public final boolean voltageAuto;
        /** 本次勾选的可访问维度（原始展示名）。 */
        public final String[] accessibleDimensions;
        final Map<ItemKey, Integer> stockAtSolve;
        final List<?> contextAtSolve;

        private Snapshot(long serial, State state, int generation, ItemKey target, int count,
                         FeasibilitySimulator.SimulationResult result, ProductionPlan plan,
                         String replayFailure, String error, long startedAtMs, long finishedAtMs,
                         int maxVoltageTier, boolean voltageAuto, String[] accessibleDimensions,
                         Map<ItemKey, Integer> stockAtSolve, List<?> contextAtSolve) {
            this.serial = serial;
            this.state = state;
            this.generation = generation;
            this.target = target;
            this.count = count;
            this.result = result;
            this.plan = plan;
            this.replayFailure = replayFailure;
            this.error = error;
            this.startedAtMs = startedAtMs;
            this.finishedAtMs = finishedAtMs;
            this.maxVoltageTier = maxVoltageTier;
            this.voltageAuto = voltageAuto;
            this.accessibleDimensions = accessibleDimensions != null ? accessibleDimensions.clone() : new String[0];
            this.stockAtSolve = stockAtSolve;
            this.contextAtSolve = contextAtSolve;
        }

        private static Snapshot idle() {
            return new Snapshot(0L, State.IDLE, 0, null, 0, null, null, null, null, 0L, 0L,
                    -1, false, new String[0], null, null);
        }

        private static Snapshot running(long serial, int generation, ItemKey target, int count, long startedAtMs,
                                        int maxVoltageTier, boolean voltageAuto, String[] dims,
                                        Map<ItemKey, Integer> stock, List<?> context) {
            return new Snapshot(serial, State.RUNNING, generation, target, count, null, null, null, null,
                    startedAtMs, 0L, maxVoltageTier, voltageAuto, dims, stock, context);
        }

        private static Snapshot ready(long serial, int generation, ItemKey target, int count,
                                      FeasibilitySimulator.SimulationResult result, ProductionPlan plan,
                                      String replayFailure, long startedAtMs, long finishedAtMs,
                                      int maxVoltageTier, boolean voltageAuto, String[] dims,
                                      Map<ItemKey, Integer> stock, List<?> context) {
            return new Snapshot(serial, State.READY, generation, target, count, result, plan, replayFailure, null,
                    startedAtMs, finishedAtMs, maxVoltageTier, voltageAuto, dims, stock, context);
        }

        private static Snapshot error(long serial, int generation, ItemKey target, int count, String error,
                                      long startedAtMs, long finishedAtMs, int maxVoltageTier, boolean voltageAuto,
                                      String[] dims, Map<ItemKey, Integer> stock, List<?> context) {
            return new Snapshot(serial, State.ERROR, generation, target, count, null, null, null, error,
                    startedAtMs, finishedAtMs, maxVoltageTier, voltageAuto, dims, stock, context);
        }

        private static Snapshot cancelled(long serial, int generation, ItemKey target, int count, long startedAtMs,
                                          long finishedAtMs, int maxVoltageTier, boolean voltageAuto, String[] dims,
                                          Map<ItemKey, Integer> stock, List<?> context) {
            return new Snapshot(serial, State.CANCELLED, generation, target, count, null, null, null, null,
                    startedAtMs, finishedAtMs, maxVoltageTier, voltageAuto, dims, stock, context);
        }

        /** 目标展示名（无目标时为占位文本）。 */
        public String targetName() {
            return target != null ? target.displayName : RtsI18n.zhEn("（未选择目标）", "(no target)");
        }
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gtnhrts-feasibility-worker");
        t.setDaemon(true);
        t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
        return t;
    });

    private volatile Snapshot snapshot = Snapshot.idle();
    private volatile long activeSerial;
    private volatile long orderedSerial = -1L;
    private volatile boolean cancelled;
    private volatile Adoption adoption = Adoption.NONE;
    private volatile String adoptionNotice;
    private long serialCounter;

    private SimulationUiApi() {}

    public static SimulationUiApi get() {
        return INSTANCE;
    }

    /** 当前结果快照；世界会话已切换时旧结果自动视为 IDLE（不串台）。 */
    public Snapshot getSnapshot() {
        Snapshot s = snapshot;
        if (s == null) return Snapshot.idle();
        if (s.state != State.IDLE && s.generation != ClientWarmupManager.currentSessionGeneration()) {
            return Snapshot.idle();
        }
        return s;
    }

    public boolean isRunning() {
        return getSnapshot().state == State.RUNNING;
    }

    /** 当前结果是否已通过 {@link #order()} 下过单（同一次仿真结果只允许下一次单）。 */
    public boolean isOrdered() {
        Snapshot s = snapshot;
        return s != null && s.state == State.READY && orderedSerial == s.serial;
    }

    /** 最近一次仿真的回填结果；PENDING = 已排队等主线程执行回填。 */
    public Adoption getAdoption() {
        return adoption;
    }

    /** 回填未成功（手选冲突 / 没有匹配订单 / 内部错误）时给玩家看的说明；其它情况为 null。 */
    public String getAdoptionNotice() {
        return adoptionNotice;
    }

    /** 设置页展示用：当前自动档推断出的站点电压等级（0=ULV/蒸汽 … 9=UHV）。 */
    public static int inferVoltageTier(List<WorldStation> stations) {
        int max = 0;
        if (stations != null) {
            for (WorldStation station : stations) {
                if (station != null) max = Math.max(max, station.tier);
            }
        }
        return Math.max(0, Math.min(9, max));
    }

    /**
     * 主动发起一次仿真（必须在客户端主线程调用）。返回 false 表示无法开始（不在世界/输入非法/快照失败）。
     * 每次调用都会取消上一次尚未完成的仿真；结果通过 {@link #getSnapshot()} 发布。
     */
    public boolean request(ItemKey target, int count) {
        return request(target, count, false);
    }

    public boolean request(ItemKey target, int count, boolean topUp) {
        return request(target,count,topUp,new ToolPolicy());
    }

    private volatile SearchSession activeSearch;

    public SearchSession session() {
        SearchSession s=activeSearch;
        return s!=null && activeSerial==s.serial && snapshot.serial==s.serial ? s:null;
    }

    public boolean request(ItemKey target, int count, boolean topUp, ToolPolicy policy) {
        return request(target,count,topUp,policy,null);
    }

    public boolean request(ItemKey target, int count, boolean topUp, ToolPolicy policy,
                           com.google.gson.JsonObject searchArgs) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || target == null || count <= 0) return false;
        final int generation = ClientWarmupManager.currentSessionGeneration();
        final long startedAt = System.currentTimeMillis();
        final long serial = ++serialCounter;
        // 先让旧任务失效：旧 worker 每步都检查 serial/cancelled/generation。
        activeSerial = serial;
        activeSearch = null;
        cancelled = true;
        orderedSerial = -1L;
        adoption = Adoption.NONE;
        adoptionNotice = null;
        final BlockPos3 feet;
        final List<WorldStation> stations;
        final Map<ItemKey, Integer> stock;
        final ItemKey cell;
        final List<?> context;
        try {
            feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            stations = new ArrayList<>(StationRegistry.get().getPlanningStations(mc.theWorld, feet));
            stock = new LinkedHashMap<>(StationRegistry.get().collectAvailableStock(mc.thePlayer));
            cell = ItemKeyAdapter.getUniversalFluidCellKey();
            context = QueuePlanCache.context(generation, InGameRecipeSource.get().getIndexRevision(),
                    StorageAccessConfig.get().getRevision(), RtsI18n.activeLanguageCode(), feet, cell, stations);
        } catch (Throwable error) {
            GtnhRtsMod.LOG.error("Could not snapshot state for feasibility simulation", error);
            snapshot = Snapshot.error(serial, generation, target, count,
                    RtsI18n.zhEn("采集库存/站点快照失败，未开始仿真。", "Could not snapshot stock/stations; simulation not started."),
                    startedAt, System.currentTimeMillis(), -1, false, new String[0], null, null);
            return false;
        }
        // 仿真时读取（必要时生成默认）可获取资源配置；用户手工修改在每次求解前重新读取。
        GatherableResources resources;
        try {
            resources = GatherableResources.reload();
        } catch (Throwable error) {
            GtnhRtsMod.LOG.warn("Could not reload gatherable_resources.json; using cached instance", error);
            resources = GatherableResources.get();
        }
        final int configuredTier = RtsConfig.simulationMaxVoltageTier;
        final boolean voltageAuto = configuredTier < 0;
        final int effectiveTier = voltageAuto ? inferVoltageTier(stations)
                : Math.max(0, Math.min(9, configuredTier));
        final String[] dims = RtsConfig.normalizeSimulationDimensions(RtsConfig.simulationDimensions);
        final Set<String> accessible = new LinkedHashSet<>();
        for (String dim : dims) {
            if (dim != null && !dim.trim().isEmpty()) accessible.add(dim.trim());
        }
        snapshot = Snapshot.running(serial, generation, target, count, startedAt,
                effectiveTier, voltageAuto, dims, stock, context);
        cancelled = false;
        final GatherableResources settingsResources = resources;
        try {
            final SearchSession search=searchArgs==null?null:new SearchSession(snapshot,searchArgs,stations);
            activeSearch=search;
            executor.submit(() -> runSimulation(serial, generation, target, count, stock, stations, cell, feet,
                    context, effectiveTier, voltageAuto, dims, accessible, settingsResources, startedAt, topUp, policy, search));
        } catch (Throwable error) {
            GtnhRtsMod.LOG.error("Could not submit feasibility simulation", error);
            snapshot = Snapshot.error(serial, generation, target, count,
                    RtsI18n.zhEn("仿真后台线程不可用，未开始仿真。", "Feasibility worker unavailable; simulation not started."),
                    startedAt, System.currentTimeMillis(), effectiveTier, voltageAuto, dims, stock, context);
            return false;
        }
        return true;
    }

    /** 取消进行中的仿真；已有结果不受影响（仅 RUNNING 状态转为 CANCELLED）。 */
    public void cancel() {
        cancelled = true;
        Snapshot current = snapshot;
        if (current != null && current.state == State.RUNNING) {
            activeSerial = current.serial + 1L;
            snapshot = Snapshot.cancelled(current.serial, current.generation, current.target, current.count,
                    current.startedAtMs, System.currentTimeMillis(), current.maxVoltageTier, current.voltageAuto,
                    current.accessibleDimensions, current.stockAtSolve, current.contextAtSolve);
        }
    }

    /** 世界卸载/会话切换时清理（由 {@code ClientWarmupManager.onWorldUnload} 调用）。 */
    public void onWorldUnload() {
        activeSearch=null;
        cancelled = true;
        activeSerial = ++serialCounter;
        orderedSerial = -1L;
        Snapshot current = snapshot;
        if (current != null && current.state == State.RUNNING) {
            snapshot = Snapshot.cancelled(current.serial, current.generation, current.target, current.count,
                    current.startedAtMs, System.currentTimeMillis(), current.maxVoltageTier, current.voltageAuto,
                    current.accessibleDimensions, current.stockAtSolve, current.contextAtSolve);
        }
    }

    private boolean superseded(long serial, int generation) {
        return cancelled || serial != activeSerial
                || generation != ClientWarmupManager.currentSessionGeneration();
    }

    private void runSimulation(final long serial, final int generation, final ItemKey target, final int count,
                               final Map<ItemKey, Integer> stock, final List<WorldStation> stations,
                               final ItemKey cell, final BlockPos3 feet, final List<?> context,
                               final int effectiveTier, final boolean voltageAuto, final String[] dims,
                               final Set<String> accessible, final GatherableResources resources,
                               final long startedAt, final boolean topUp, final ToolPolicy policy, final SearchSession search) {
        BooleanSupplier cancel = () -> superseded(serial, generation);
        try {
            if (cancel.getAsBoolean()) return;
            FeasibilitySimulator.Options options = new FeasibilitySimulator.Options();
            options.maxVoltageTier = effectiveTier;
            options.accessibleDimensions = new LinkedHashSet<>(accessible);
            options.gatherProvider = FeasibilitySimulator.gatherProvider(resources);
            options.maxTimeMs = SIMULATION_MAX_TIME_MS;
            options.maxNodes = SIMULATION_MAX_NODES;
            options.origin = feet;
            options.craftGoal = !topUp;
            options.policy = policy;
            if (search!=null) {
                var solution=search.run(stations,options,cancel);
                if (!cancel.getAsBoolean()) snapshot=Snapshot.ready(serial,generation,target,count,
                        solution==null?null:solution.result(),null,null,startedAt,System.currentTimeMillis(),
                        effectiveTier,voltageAuto,dims,stock,context);
                return;
            }
            FeasibilitySimulator.SimulationResult result = FeasibilitySimulator.simulate(target, count, stock,
                    stations, InGameRecipeSource.get(), options, cancel);
            logSimulationDiagnostics(target, count, stock, stations, effectiveTier, result);
            if (superseded(serial, generation)) return;
            ProductionPlan plan = null;
            String replayFailure = null;
            if (result.replayable()) {
                // FEASIBLE 且无缺口：交给现有 replay 路径生成真实 stages（失败不得下单）。
                try {
                    plan = FeasibilitySimulator.replayWitness(result, stock, stations, InGameRecipeSource.get(),
                            cell, feet, cancel);
                } catch (CancellationException e) {
                    if (superseded(serial, generation)) return;
                    replayFailure = RtsI18n.zhEn("执行复算被中断，未生成可执行方案。",
                            "Replay was interrupted; no executable plan was produced.");
                } catch (RuntimeException e) {
                    GtnhRtsMod.LOG.warn("Feasibility replay failed for " + target, e);
                    replayFailure = RtsI18n.zhEn("执行复算失败，未生成可执行方案。",
                            "Replay failed; no executable plan was produced.");
                }
                if (plan != null && !plan.success) plan = null;
                if (plan != null) {
                    // 熔炉燃料不是配方输入，而是执行期按燃烧 tick 消耗；仿真/回放成功不代表烧得起来。
                    String fuelIssue = checkFurnaceFuel(plan, stock);
                    if (fuelIssue != null) {
                        plan = null;
                        replayFailure = fuelIssue;
                        GtnhRtsMod.LOG.info("[FeasibilitySim] fuel check blocked ordering for {} x{}: {}",
                                target.canonicalKey(), count, fuelIssue);
                    }
                }
                if (plan == null && replayFailure == null) {
                    replayFailure = RtsI18n.zhEn("执行复算未通过（可能缺工具、容器或配方细节），未生成可执行方案。",
                            "Replay did not confirm the witness (tools/containers/recipe details); no executable plan was produced.");
                }
            }
            if (superseded(serial, generation)) return;
            snapshot = Snapshot.ready(serial, generation, target, count, result, plan, replayFailure,
                    startedAt, System.currentTimeMillis(), effectiveTier, voltageAuto, dims, stock, context);
            if (!topUp && plan != null && plan.success) {
                // 成功：把整棵树回填到「配方树」对应订单（主线程），之后按配方树的「生产」下单。
                adoption = Adoption.PENDING;
                scheduleAdoptIntoRecipeTree(serial, generation, target, count, plan, stock, context);
            }
            GtnhRtsMod.LOG.info("[FeasibilitySim] {} x{} -> {} | nodes={} time={}ms | replay={}",
                    target.canonicalKey(), count, result.status,
                    result.stats != null ? result.stats.nodes : -1,
                    result.stats != null ? result.stats.elapsedMs : -1L,
                    plan != null ? plan.stages.size() + " stages" : "none");
        } catch (CancellationException e) {
            // cancel()/新请求已经发布了相应状态；被新请求取代则静默丢弃。
        } catch (Throwable error) {
            if (superseded(serial, generation)) return;
            GtnhRtsMod.LOG.error("Feasibility simulation failed for " + target, error);
            snapshot = Snapshot.error(serial, generation, target, count,
                    RtsI18n.zhEn("仿真内部错误：", "Feasibility simulation error: ")
                            + error.getClass().getSimpleName()
                            + (error.getMessage() != null ? " - " + error.getMessage() : ""),
                    startedAt, System.currentTimeMillis(), effectiveTier, voltageAuto, dims, stock, context);
        }
    }

    /**
     * 原版熔炉燃料复核：配方/回放只核对配方输入；燃料（煤、木炭、焦煤、原木等）是执行期按燃烧 tick 消耗的。
     * 若回放出的真实 stages 含原版熔炉阶段，就按「batches × 单批燃烧 tick」估算所需燃烧时间，并核对当前
     * 库存（背包 + 可读仓储）里可用燃料能烧多久；不足则不允许下单（返回给 UI 的 replayFailure 文案）。
     */
    public static String checkFurnaceFuel(ProductionPlan plan, Map<ItemKey, Integer> stock) {
        if (plan == null || plan.stages == null || plan.stages.isEmpty()) return null;
        long requiredBurn = 0L;
        int furnaceStages = 0;
        for (ProductionPlan.PlannedStage stage : plan.stages) {
            if (stage == null || stage.recipe == null || stage.station == null) continue;
            boolean furnace = stage.station.type == StationType.VANILLA_FURNACE
                    || stage.recipe.kind == RecipeStep.Kind.SMELTING
                    || "vanilla:furnace".equals(stage.recipe.machineId);
            if (!furnace) continue;
            requiredBurn += (long) Math.max(1, stage.batches) * Math.max(1, stage.recipe.durationTicks);
            furnaceStages++;
        }
        if (furnaceStages == 0 || requiredBurn <= 0L) return null;
        long availableBurn = 0L;
        if (stock != null) {
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                ItemKey key = e.getKey();
                int count = e.getValue() == null ? 0 : e.getValue();
                if (key == null || count <= 0) continue;
                try {
                    ItemStack sample = ItemKeyAdapter.toStack(key);
                    if (sample == null || !MachineProcessAction.isSafeFurnaceFuelStack(sample)) continue;
                    int burn = TileEntityFurnace.getItemBurnTime(sample);
                    if (burn > 0) {
                        availableBurn += (long) count * burn;
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (availableBurn >= requiredBurn) return null;
        long missingBurn = requiredBurn - availableBurn;
        long approxCoal = (missingBurn + 1599L) / 1600L;
        return RtsI18n.zhEn(
                "缺熔炉燃料：熔炉阶段需约 " + requiredBurn + " tick 燃烧时间，当前库存可用燃料只有 "
                        + availableBurn + " tick（约差 " + approxCoal + " 个煤炭）。燃料不是配方输入、是执行期消耗；"
                        + "请先备好燃料（煤炭/木炭/焦煤/原木等）再重新仿真下单。",
                "Not enough furnace fuel: smelting stage(s) need ~" + requiredBurn + " burn ticks but stock only provides "
                        + availableBurn + " (about " + approxCoal + " coal short). Fuel is consumed at execution time and is not "
                        + "a recipe input; stock fuel and simulate again.");
    }

    /** 把“回填配方树”切回主线程（worker 线程不能直接改队列/UI 状态）。 */
    private void scheduleAdoptIntoRecipeTree(final long serial, final int generation, final ItemKey target,
                                             final int count, final ProductionPlan plan,
                                             final Map<ItemKey, Integer> stock, final List<?> context) {
        final Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) {
            adoption = Adoption.FAILED;
            adoptionNotice = RtsI18n.zhEn("仿真成功，但界面不可用，没有回填配方树。",
                    "Simulation succeeded, but the UI is unavailable; the recipe tree was not filled.");
            return;
        }
        try {
            mc.func_152344_a(() -> adoptIntoRecipeTree(serial, generation, target, count, plan, stock, context));
        } catch (Throwable t) {
            adoption = Adoption.FAILED;
            adoptionNotice = RtsI18n.zhEn("仿真成功，但安排回填配方树失败（详见日志）。",
                    "Simulation succeeded, but scheduling the recipe-tree fill failed (see log).");
            GtnhRtsMod.LOG.warn("[FeasibilitySim] could not schedule recipe-tree adoption", t);
        }
    }

    /**
     * 主线程：仿真回放成功 → 把整棵树回填到「配方树」对应订单（entry.lastPlan + 仿真 prepared plan）。
     * 之后用户在配方树页看到这棵树并点「生产」；启动时 TaskManager.launchQueueEntry 会用 entry 上的
     * prepared plan（仍做新鲜度核对），过期则回退普通重规划。失败/UNKNOWN 不回填（留在仿真页展示）。
     */
    private void adoptIntoRecipeTree(long serial, int generation, ItemKey target, int count,
                                     ProductionPlan plan, Map<ItemKey, Integer> stock, List<?> context) {
        try {
            Snapshot snap = snapshot;
            if (snap == null || snap.serial != serial || snap.plan != plan) return;
            if (cancelled || generation != ClientWarmupManager.currentSessionGeneration()) return;
            ProductionQueue queue = ProductionQueue.get();
            int index = findAdoptableEntry(queue, target, count);
            if (index < 0) {
                adoption = Adoption.NO_MATCHING_ENTRY;
                adoptionNotice = RtsI18n.zhEn(
                        "仿真成功，但队列里已没有目标/数量都匹配的订单（可能刚改过数量或被移除），没有回填配方树；"
                                + "请保持订单不变再仿真一次。",
                        "Simulation succeeded, but no queued order matches this target and count any more "
                                + "(count edited or removed); the recipe tree was not filled. Simulate again with the order unchanged.");
                GtnhRtsMod.LOG.info("[FeasibilitySim] no matching queue entry for recipe-tree adoption: {} x{}",
                        target.canonicalKey(), count);
                return;
            }
            ProductionQueue.QueueEntry entry = queue.getEntries().get(index);
            if (entry == null || entry.target == null || !entry.target.equals(target) || entry.getCount() != count) {
                adoption = Adoption.NO_MATCHING_ENTRY;
                adoptionNotice = RtsI18n.zhEn(
                        "仿真成功，但目标订单已变化，没有回填配方树；请重新仿真。",
                        "Simulation succeeded, but the target order changed; the recipe tree was not filled. Simulate again.");
                return;
            }
            // 手选优先：订单有手动树 / 手选配方 / 生效的 pin（含收藏、样板）时不用仿真路线覆盖。
            List<String> conflicts = SimulationAdoptionPolicy.conflicts(entry,
                    queue.getEffectivePinnedRecipes(entry), plan);
            if (!conflicts.isEmpty()) {
                adoption = Adoption.HAND_PICKED;
                StringBuilder joined = new StringBuilder();
                int shown = 0;
                for (String conflict : conflicts) {
                    if (shown++ >= 4) { joined.append(" …"); break; }
                    if (joined.length() > 0) joined.append("、");
                    joined.append(conflict);
                }
                adoptionNotice = RtsI18n.zhEn(
                        "仿真成功，但该订单有手选（" + joined + "）：手选优先，未回填配方树。"
                                + "要按仿真方案走，请先清除该单的手选/配方 pin/收藏/样板（或关闭手动树）再重新仿真。",
                        "Simulation succeeded, but this order has manual choices (" + joined + "): hand-picks win, "
                                + "so the recipe tree was not replaced. Clear the order's picks/pins/favorites/patterns "
                                + "(or leave manual mode) and simulate again.");
                GtnhRtsMod.LOG.info("[FeasibilitySim] recipe-tree adoption skipped: hand-picked order #{} ({} x{}): {}",
                        index, target.canonicalKey(), count, conflicts);
                return;
            }
            entry.adoptSimulationPlan(plan, stock, context);
            adoption = Adoption.ADOPTED;
            adoptionNotice = null;
            queue.clearLastDiagnosticPlan();
            queue.setSelectedIndex(index);
            // 丢弃普通预览快照/诊断；tickQueuePreview 在回填存在期间暂停，配方树直接显示回填的 lastPlan。
            CraftingUiApi.get().clearRecipeChoiceCache();
            GtnhRtsMod.LOG.info("[FeasibilitySim] Adopted simulated tree into recipe-tree entry #{} ({} x{}, {} stage(s))",
                    index, target.canonicalKey(), count, plan.stages == null ? 0 : plan.stages.size());
        } catch (Throwable t) {
            adoption = Adoption.FAILED;
            adoptionNotice = RtsI18n.zhEn("仿真成功，但回填配方树时出错（详见日志）。",
                    "Simulation succeeded, but filling the recipe tree failed (see log).");
            GtnhRtsMod.LOG.warn("[FeasibilitySim] recipe-tree adoption failed", t);
        }
    }

    /** 选择回填目标：同目标、同数量；优先当前选中的那一条。数量变了就不回填（避免计划目标数量对不上）。 */
    private static int findAdoptableEntry(ProductionQueue queue, ItemKey target, int count) {
        if (queue == null || target == null) return -1;
        List<ProductionQueue.QueueEntry> entries = queue.getEntries();
        if (entries == null || entries.isEmpty()) return -1;
        int selected = queue.getSelectedIndex();
        int firstMatch = -1;
        for (int i = 0; i < entries.size(); i++) {
            ProductionQueue.QueueEntry e = entries.get(i);
            if (e == null || e.target == null || !e.target.equals(target) || e.getCount() != count) continue;
            if (i == selected) return i;
            if (firstMatch < 0) firstMatch = i;
        }
        return firstMatch;
    }

    /** 找到已回填该仿真计划的订单下标；没有则 -1（此时才新建条目）。 */
    private static int findSimulationEntryIndex(ProductionQueue queue, ProductionPlan plan) {
        if (queue == null || plan == null) return -1;
        List<ProductionQueue.QueueEntry> entries = queue.getEntries();
        if (entries == null) return -1;
        for (int i = 0; i < entries.size(); i++) {
            ProductionQueue.QueueEntry e = entries.get(i);
            if (e != null && e.getSimulationPlan() == plan) return i;
        }
        return -1;
    }

    /**
     * 临时诊断：把仿真用到的库存/站点/候选配方/拒因写进日志，便于定位「粗锡矿石→锡锭」这类路线为何没被选中。
     * 只读、只写日志；定位完可整段删除。
     */
    private static void logSimulationDiagnostics(ItemKey target, int count, Map<ItemKey, Integer> stock,
                                                 List<WorldStation> stations, int effectiveTier,
                                                 FeasibilitySimulator.SimulationResult result) {
        try {
            StringBuilder sb = new StringBuilder("[SimDiag] target=").append(target.canonicalKey())
                    .append(" x").append(count).append(" tier=").append(effectiveTier)
                    .append(" stations=").append(stations == null ? 0 : stations.size())
                    .append(" stockSize=").append(stock == null ? 0 : stock.size());
            if (stations != null) {
                for (WorldStation st : stations) {
                    sb.append(" | st=").append(st == null ? "null" : (st.type + "/" + st.machineId + "/tier=" + st.tier));
                }
            }
            if (stock != null) {
                for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                    ItemKey k = e.getKey();
                    if (k == null) continue;
                    String n = k.displayName == null ? "" : k.displayName;
                    String ck = k.canonicalKey();
                    if (n.contains("锡") || ck.toLowerCase(java.util.Locale.ROOT).contains("tin")
                            || ck.startsWith("gregtech:gt.metaitem.03@5057") || ck.startsWith("gregtech:gt.metaitem.01@3057")
                            || ck.startsWith("gregtech:gt.metaitem.01@5057") || ck.startsWith("gregtech:gt.metaitem.01@11057")) {
                        sb.append(" | stock ").append(ck).append("(").append(n).append(")=").append(e.getValue());
                    }
                }
            }
            appendCandidateDiag(sb, "root", target);
            if (result != null && result.gaps != null) {
                for (FeasibilitySimulator.Gap g : result.gaps) {
                    if (g != null && g.item != null) appendCandidateDiag(sb, "gap", g.item);
                }
            }
            if (result != null) {
                sb.append(" | status=").append(result.status);
                if (result.stats != null) {
                    sb.append(" trunc=").append(result.stats.truncation).append(" nodes=").append(result.stats.nodes)
                            .append(" candidatesTried=").append(result.stats.candidatesTried)
                            .append(" probeTruncated=").append(result.stats.probeTruncated)
                            .append(" rejections=").append(result.stats.rejectionCount)
                            .append(" gatherLeaves=").append(result.stats.gatherLeaves);
                }
                sb.append(" | gaps=").append(result.gaps == null ? 0 : result.gaps.size());
                if (result.gaps != null) {
                    for (FeasibilitySimulator.Gap g : result.gaps) {
                        sb.append(" [").append(g.kind).append(":").append(g.item == null ? "-" : g.item.canonicalKey())
                                .append(" x").append(g.missingCount).append("]");
                    }
                }
                if (result.rejections != null) {
                    int shown = 0;
                    for (FeasibilitySimulator.Rejection r : result.rejections) {
                        if (shown++ >= 40) break;
                        sb.append(" | rej=").append(r.reason)
                                .append(" item=").append(r.item == null ? "-" : r.item.canonicalKey())
                                .append(" recipe=").append(r.recipe == null ? "-" : r.recipe.recipeId)
                                .append(" alt=").append(r.alt == null ? "-" : r.alt.canonicalKey())
                                .append(" :: ").append(r.detail);
                    }
                }
            }
            GtnhRtsMod.LOG.info(sb.toString());
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[SimDiag] failed", t);
        }
    }

    private static void appendCandidateDiag(StringBuilder sb, String tag, ItemKey item) {
        if (item == null) return;
        List<RecipeStep> list;
        try {
            list = InGameRecipeSource.get().enabledProductionRecipes(item);
        } catch (Throwable t) {
            sb.append(" | cands[").append(tag).append("=").append(item.canonicalKey()).append("] ERROR ").append(t);
            return;
        }
        sb.append(" | cands[").append(tag).append("=").append(item.canonicalKey()).append("] n=")
                .append(list == null ? 0 : list.size());
        if (list == null) return;
        int shown = 0;
        for (RecipeStep step : list) {
            if (step == null) continue;
            boolean interesting = step.kind == RecipeStep.Kind.SMELTING
                    || step.kind == RecipeStep.Kind.CRAFTING_2X2 || step.kind == RecipeStep.Kind.CRAFTING_3X3
                    || "vanilla:furnace".equals(step.machineId);
            if (!interesting) continue;
            if (shown++ >= 60) break;
            sb.append(" :: ").append(step.kind).append("|").append(step.machineId).append("|minTier=").append(step.minTier)
                    .append("|id=").append(step.recipeId).append("|out=").append(step.primaryOutput == null ? "-" : step.primaryOutput.canonicalKey())
                    .append("x").append(step.primaryOutputCount);
            for (IngredientSpec spec : step.inputs) {
                if (spec == null) continue;
                sb.append(" in{").append(spec.count).append("x ").append(spec.label).append("=[");
                int j = 0;
                for (ItemKey a : spec.alternatives) {
                    if (j++ >= 6) break;
                    sb.append(a == null ? "null" : a.canonicalKey()).append(",");
                }
                sb.append("]}");
            }
        }
        sb.append(" | shownInteresting=").append(shown);
    }

    /**
     * 「按此方案下单」：仅当最近一次仿真为 FEASIBLE、replayable、replay 成功且当前快照仍新鲜时允许。
     * 成功路径：入队 → {@link TaskManager#startQueueEntryWithPreparedPlan} → 现有执行/恢复；忙或过期时只入队并回退普通规划。
     */
    public UiActionResult order() {
        Snapshot snap = snapshot;
        if (snap == null || snap.state == State.RUNNING) {
            return UiActionResult.fail("NOT_READY", RtsI18n.zhEn("仿真尚未完成，不能下单。", "Simulation is not finished yet."));
        }
        if (snap.state == State.CANCELLED) {
            return UiActionResult.fail("NOT_READY", RtsI18n.zhEn("仿真已取消，不能下单。", "Simulation was cancelled."));
        }
        if (snap.state == State.ERROR || snap.result == null) {
            return UiActionResult.fail("NOT_READY", RtsI18n.zhEn("没有可下单的仿真结果。", "No simulation result to order."));
        }
        FeasibilitySimulator.SimulationResult result = snap.result;
        if (result.status == FeasibilitySimulator.Status.UNKNOWN) {
            return UiActionResult.fail("UNKNOWN", RtsI18n.zhEn(
                    "未能在预算内求解（待核实），不代表缺料；请重新仿真或放宽设置后再试。",
                    "Not solved within budget (unverified). This does not mean materials are missing."));
        }
        if (result.status == FeasibilitySimulator.Status.INFEASIBLE) {
            return UiActionResult.fail("INFEASIBLE", RtsI18n.zhEn("当前设置下不可行，不能下单。", "Infeasible under current settings; cannot order."));
        }
        if (!result.replayable()) {
            if (result.hasGatherGaps()) {
                return UiActionResult.fail("NEED_GATHER", RtsI18n.zhEn(
                        "可行，但需先采集缺口材料；现有执行器不会自动采集，备齐后请重新仿真。",
                        "Feasible only after gathering the listed gaps; the executor does not auto-gather. Gather them and simulate again."));
            }
            if (result.hasUnverifiedTools()) {
                return UiActionResult.fail("TOOL_UNVERIFIED", RtsI18n.zhEn(
                        "工具/催化剂未在库存，v1 未核实其可制作性；请补齐后重新仿真。",
                        "Tool/catalyst is not in stock and its craftability is unverified in v1; restock and simulate again."));
            }
            return UiActionResult.fail("NOT_REPLAYABLE", RtsI18n.zhEn("存在未核实分支，暂不能下单。", "Unverified branches remain; cannot order."));
        }
        if (snap.plan == null || !snap.plan.success) {
            return UiActionResult.fail("REPLAY_FAILED", RtsI18n.zhEn(
                    "仿真通过但执行复算未通过（待核实），不能下单；请重新仿真。",
                    "Simulation passed but replay did not confirm it (unverified); cannot order. Run the simulation again."));
        }
        if (orderedSerial == snap.serial) {
            return UiActionResult.fail("ALREADY_ORDERED", RtsI18n.zhEn(
                    "这份仿真结果已经下过单了；如需再次下单请重新仿真。",
                    "This simulation result has already been ordered; run it again to order once more."));
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return UiActionResult.notInWorld();
        final int generation = ClientWarmupManager.currentSessionGeneration();
        if (generation != snap.generation) {
            return UiActionResult.fail("STALE", RtsI18n.zhEn("世界已切换，请重新仿真。", "The world changed; run the simulation again."));
        }
        final BlockPos3 feet;
        final List<WorldStation> stations;
        final Map<ItemKey, Integer> stock;
        final ItemKey cell;
        final List<?> context;
        try {
            feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            stations = new ArrayList<>(StationRegistry.get().getPlanningStations(mc.theWorld, feet));
            stock = new LinkedHashMap<>(StationRegistry.get().collectAvailableStock(mc.thePlayer));
            cell = ItemKeyAdapter.getUniversalFluidCellKey();
            context = QueuePlanCache.context(generation, InGameRecipeSource.get().getIndexRevision(),
                    StorageAccessConfig.get().getRevision(), RtsI18n.activeLanguageCode(), feet, cell, stations);
        } catch (Throwable error) {
            GtnhRtsMod.LOG.error("Could not snapshot live state before ordering simulated plan", error);
            return UiActionResult.fail("SNAPSHOT_FAILED", RtsI18n.zhEn("读取当前库存/站点失败，未下单。", "Could not read live stock/stations; not ordered."));
        }
        // 下单前新鲜度复核：任何影响该计划的库存/站点/配方/设置/语言变化都要求重新仿真。
        if (!PreparedPlanPolicy.fresh(snap.plan, snap.target, snap.count, snap.contextAtSolve, context,
                snap.stockAtSolve, stock, cell)) {
            return UiActionResult.fail("STALE", RtsI18n.zhEn(
                    "库存、站点或配方已变化，请重新仿真后再下单。",
                    "Stock, stations or recipes changed; run the simulation again before ordering."));
        }
        ProductionQueue queue = ProductionQueue.get();
        queue.clearLastDiagnosticPlan();
        // 仿真成功已回填到某条已有订单（配方树）时，直接启动那一条，不再另建重复订单。
        int index = findSimulationEntryIndex(queue, snap.plan);
        if (index < 0) {
            ItemStack icon = null;
            try {
                icon = ItemKeyAdapter.toStack(snap.target);
            } catch (Throwable ignored) {}
            index = queue.addNewEntryWithPinnedRecipe(snap.target, icon, snap.count, null);
            if (index < 0) {
                return UiActionResult.fail("QUEUE_FAILED", RtsI18n.zhEn("无法创建生产队列条目。", "Could not create a production queue entry."));
            }
        }
        queue.setSelectedIndex(index);
        orderedSerial = snap.serial;
        boolean started = TaskManager.get().startQueueEntryWithPreparedPlan(index, snap.plan, snap.stockAtSolve, context);
        CraftingUiApi.get().requestQueuePreview();
        if (!started) {
            return UiActionResult.ok(RtsI18n.zhEn(
                    "已加入队列；当前有任务在运行或状态刚发生变化。稍后在队列点「生产」会按现有流程重新规划。",
                    "Queued. A task is running or state just changed; click Start later and the normal flow will replan."));
        }
        return UiActionResult.ok(RtsI18n.zhEn(
                "已按仿真方案开始生产（" + snap.plan.stages.size() + " 个阶段）。",
                "Started production with the simulated plan (" + snap.plan.stages.size() + " stage(s))."));
    }
}
