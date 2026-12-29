package com.rtsforeman.legacy.craftorder;

import com.google.gson.JsonObject;
import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.api.ui.CraftingUiApi;
import com.rtsforeman.legacy.api.ui.SimulationUiApi;
import com.rtsforeman.legacy.building.construction.BatchSitePlanner;
import com.rtsforeman.legacy.building.construction.BuildDevice;
import com.rtsforeman.legacy.building.construction.BuildDeviceCatalog;
import com.rtsforeman.legacy.building.construction.BuildOrder;
import com.rtsforeman.legacy.building.construction.BuildOrderManager;
import com.rtsforeman.legacy.building.construction.BuildOrderStore;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.client.lifecycle.ClientWarmupManager;
import com.rtsforeman.legacy.external.RtsCraftTreeAdapter;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.execution.TaskReport;
import com.rtsforeman.legacy.production.recipe.FeasibilitySimulator;
import com.rtsforeman.legacy.production.recipe.GatherableResources;
import com.rtsforeman.legacy.production.recipe.InGameRecipeSource;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.ProductionQueue;
import com.rtsforeman.legacy.production.recipe.QueuePlanCache;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.WorldStation;
import com.rtsforeman.legacy.workflow.WorkflowGate;
import net.minecraft.client.Minecraft;
import com.rtsforeman.legacy.production.recipe.ToolLedger;
import com.rtsforeman.legacy.production.recipe.ToolPolicy;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** MES ordinary queue. Keep a single head per world and dimension, and recheck the
 * current step before dispatch. Temporary repairs never replace the confirmed goals. */
public final class CraftOrderRuntime {
    private static final CraftOrderRuntime INSTANCE = new CraftOrderRuntime();

    /** 轮询间隔：普通状态检查 / 空闲扫描。 */
    private static final long POLL_INTERVAL_MS = 1500L;
    /** 门控暂时不放行 / 忙等待时的重试间隔。 */
    private static final long GATED_POLL_MS = 500L;
    private static final long IDLE_POLL_MS = 1500L;

    /** 单任务预检仿真的小预算（在主线程同步跑，别太久）。 */
    private static final long PREFLIGHT_MAX_TIME_MS = 1200L;
    private static final int PREFLIGHT_MAX_NODES = 15000;
    private static final int PREFLIGHT_SERIALIZE_MAX_NODES = 4000;

    /** 启动后多久仍无执行迹象就认为队列条目没跑起来。 */
    private static final long CRAFT_START_GRACE_MS = 20_000L;
    private static final long CRAFT_TIMEOUT_MS = 15L * 60L * 1000L;
    private static final long PLACE_TIMEOUT_MS = 20L * 60L * 1000L;

    private long nextTickAtMs;

    private CraftOrderRuntime() {}

    public static ToolPolicy runningToolPolicy() {
        for (CraftOrder o : CraftOrderStore.get().list()) {
            if (o.toolPolicy == null || !CraftOrder.STATE_ACTIVE.equals(o.state) || !CraftOrderService.inWorld(o)) continue;
            CraftOrderTask t = o.executing();
            if (t == null || !CraftOrderTask.STATE_RUNNING.equals(t.state)) continue;
            if (CraftOrderTask.KIND_CRAFT.equals(t.kind)
                    && !TaskManager.get().isExecutingEntry(ProductionQueue.get().findByEntryId(t.refId))) continue;
            return o.toolPolicy;
        }
        return null;
    }

    public static CraftOrder owner(String entryId) {
        if (entryId == null) return null;
        for (CraftOrder o : CraftOrderStore.get().list()) {
            CraftOrderTask t = o.executing();
            if (t != null && entryId.equals(t.refId) && CraftOrderTask.KIND_CRAFT.equals(t.kind)
                    && CraftOrderService.inWorld(o)) return o;
        }
        return null;
    }

    public static void observe(CraftOrder o, Minecraft mc, ItemKey target, boolean finished) {
        CraftOrderTask t = o.executing();
        int inv = com.rtsforeman.legacy.production.execution.JobRecoveryManager.countTargetInInventory(mc,target);
        int gain = t.lastInventory < 0 ? 0 : Math.max(0,inv - t.lastInventory);
        if (t.expectedOutput > 0)
            gain = Math.min(gain, Math.max(0,t.expectedOutput - (t.produced - t.deliveredAtLaunch)));
        t.lastInventory = inv;
        if (gain == 0 && !finished) return;
        t.produced += gain;
        t.completedByExecutor = finished;
        CraftOrderStore.get().put(o);
    }

    public static void spaceBlocked(CraftOrder o, Minecraft mc, String reason) {
        CraftOrderTask t = o.executing();
        t.awaitingSpace = true;
        t.detail = o.lastError = reason;
        o.state = CraftOrder.STATE_BLOCKED;
        long now = System.currentTimeMillis();
        o.blockedSnapshot = spaceSnapshot(mc);
        o.recheckAt = now + 30000;
        o.addHistory(t, o.state, t.detail, now);
        get().persist(o, now);
    }

    public static CraftOrderRuntime get() {
        return INSTANCE;
    }

    /**
     * 客户端 tick 钩子入口（静态；{@code CraftOrderRuntime.get().tick(mc)} 也可用）。
     * 内部已捕获所有 Throwable，绝不向外抛。
     */
    public static void tick(Minecraft mc) {
        try {
            INSTANCE.tickInternal(mc);
        } catch (Throwable t) {
            logWarn("tick failed", t);
        }
    }

    /** 别名，方便 lead 按 onClientTick 命名接线。 */
    public static void onClientTick(Minecraft mc) {
        tick(mc);
    }

    // =====================================================================
    //  tick / 选工单
    // =====================================================================

    private void tickInternal(Minecraft mc) {
        try {
            long now = System.currentTimeMillis();
            if (mc == null || mc.thePlayer == null || mc.theWorld == null) return;
            if (now < nextTickAtMs) return;

            CraftOrder order = pickActiveOrder(mc);
            if (order == null) {
                nextTickAtMs = now + IDLE_POLL_MS;
                return;
            }

            CraftOrderTask cur = null;
            try {
                cur = order.executing();
            } catch (Throwable ignored) {
            }
            boolean running = cur != null && CraftOrderTask.STATE_RUNNING.equals(cur.state);
            boolean allowed = true;
            try {
                allowed = WorkflowGate.get().allows(now);
            } catch (Throwable t) {
                allowed = false;
            }
            if (running && WorkflowGate.get().playerControl()) {
                // An open manual machine GUI may outlive the normal CRAFT / PLACE timeout.
                cur.stateSinceMs = now;
                nextTickAtMs = now + GATED_POLL_MS;
                return;
            }
            if (!running && !allowed) {
                // 门控关闭 / 自动档未空闲：不开始新动作；已经在 RUNNING 的任务仍继续监视。
                nextTickAtMs = now + GATED_POLL_MS;
                return;
            }
            nextTickAtMs = now + POLL_INTERVAL_MS;
            stepOrder(mc, order, now, allowed);
        } catch (Throwable t) {
            logWarn("tickInternal failed", t);
        }
    }

    /** Only completed or cancelled orders release the ordinary queue. */
    private CraftOrder pickActiveOrder(Minecraft mc) {
        long now = System.currentTimeMillis();
        for (CraftOrder o : CraftOrderStore.get().list()) {
            if (!CraftOrderService.inWorld(o) || CraftOrder.STATE_DONE.equals(o.state)
                    || CraftOrder.STATE_CANCELLED.equals(o.state)) continue;
            if (CraftOrder.STATE_BLOCKED.equals(o.state) && o.recheckAt > 0 && WorkflowGate.get().allows(now)) {
                CraftOrderTask blocked = o.executing();
                int stamp = blocked != null && blocked.awaitingSpace ? spaceSnapshot(mc) : snapshot(mc);
                if (stamp != o.blockedSnapshot || now >= o.recheckAt) {
                    CraftOrderTask t = o.executing();
                    if (t == null) return null;
                    if (t.awaitingSpace) {
                        // A full bag is precisely why we need to run the deposit step. Old saves
                        // have no transient stamp. Retry once on load, then only on change or explicit retry.
                        if (o.blockedSnapshot == stamp && o.recheckAt != 1) return null;
                        var job = TaskManager.get().activeJobFor(t.refId);
                        if (job != null) {
                            if (job.isUserPaused()) job.resumeFromPause();
                            t.state = CraftOrderTask.STATE_RUNNING;
                            t.stateSinceMs = now;
                        } else t.state = CraftOrderTask.STATE_PENDING;
                        t.detail = "";
                        t.awaitingSpace = false;
                    } else t.state = CraftOrderTask.STATE_PENDING;
                    o.state = CraftOrder.STATE_ACTIVE;
                    o.recheckAt = 0;
                    o.lastError = "";
                    persist(o,now);
                }
            }
            return CraftOrder.STATE_ACTIVE.equals(o.state) && now >= o.retryAt ? o : null;
        }
        return null;
    }

    private static int spaceSnapshot(Minecraft mc) {
        var registry = StationRegistry.get();
        int capacity = 0;
        for (WorldStation s : registry.getStationsOfType(com.rtsforeman.legacy.world.StationType.STORAGE))
            capacity += java.util.Objects.hash(s.pos, registry.getKnownFreeSlots(s.pos));
        return (31 * snapshot(mc) + capacity) | 1;
    }

    private static int snapshot(Minecraft mc) {
        var registry = StationRegistry.get();
        int h = 31 * registry.collectAvailableStock(mc.thePlayer).hashCode() + StorageAccessConfig.get().getRevision();
        for (WorldStation station : registry.getPlanningStations(mc.theWorld, InputOverrideHandler.getPlayerFeet(mc.thePlayer)))
            h += java.util.Objects.hash(station.machineId, station.pos, station.tier);
        return h * 31 + mc.thePlayer.inventory.getFirstEmptyStack();
    }

    public static boolean holdBuild(String id) {
        if (id == null) return false;
        for (CraftOrder o : CraftOrderStore.get().list()) {
            CraftOrderTask step = o.executing();
            if (step != null && id.equals(step.refId) && CraftOrderTask.KIND_PLACE.equals(step.kind))
                return !CraftOrder.STATE_ACTIVE.equals(o.state) || o.retryAt > System.currentTimeMillis();
        }
        return false;
    }

    private void stepOrder(Minecraft mc, CraftOrder order, long now, boolean allowed) {
        CraftOrderTask task = null;
        try {
            task = order.executing();
        } catch (Throwable ignored) {
        }
        if (task == null
                || CraftOrderTask.STATE_DONE.equals(task.state)
                || CraftOrderTask.STATE_SKIPPED.equals(task.state)) {
            // 指针丢失 / 停留在已完成任务：找下一个未完成任务；没有则整单 DONE。
            task = order.firstUnfinished();
            if (task == null) {
                order.state = CraftOrder.STATE_DONE;
                order.pointerTaskId = "-1";
                order.lastError = "";
                order.updatedAt = CraftOrder.iso(now);
                try {
                    CraftOrderStore.get().put(order);
                } catch (Throwable ignored) {
                }
                return;
            }
            if (order.temporary.isEmpty()) order.pointerTaskId = String.valueOf(task.seq);
            order.updatedAt = CraftOrder.iso(now);
            try {
                CraftOrderStore.get().put(order);
            } catch (Throwable ignored) {
            }
        }

        if (task.state == null || task.state.isEmpty()) task.state = CraftOrderTask.STATE_PENDING;

        if (CraftOrderTask.STATE_PENDING.equals(task.state)) {
            if (!allowed) return;
            if (!order.started) {
                order.started = true;
                order.addHistory(task,"CHECKING","开始预检",now);
                persist(order,now);
            }
            if (task.ghostWaitSinceMs <= 0L) task.ghostWaitSinceMs = now;
            if (CraftOrderTask.KIND_CRAFT.equals(task.kind)) {
                startPendingCraft(mc, order, task, now);
            } else if (CraftOrderTask.KIND_PLACE.equals(task.kind)) {
                startPendingPlace(mc, order, task, now);
            } else {
                blockOrder(order, task, "未知任务类型: " + task.kind + "（只支持 CRAFT / PLACE）", now, true);
            }
        } else if (CraftOrderTask.STATE_RUNNING.equals(task.state)) {
            if (task.stateSinceMs <= 0L) task.stateSinceMs = now;
            if (CraftOrderTask.KIND_CRAFT.equals(task.kind)) {
                stepRunningCraft(mc, order, task, now);
            } else if (CraftOrderTask.KIND_PLACE.equals(task.kind)) {
                stepRunningPlace(mc, order, task, now);
            } else {
                blockOrder(order, task, "未知任务类型: " + task.kind + "（只支持 CRAFT / PLACE）", now, true);
            }
        } else {
            // BLOCKED / FAILED 但工单还是 ACTIVE（例如外部改了任务状态）→ 把工单同步成阻塞态，等 retry。
            String reason = task.detail == null || task.detail.isEmpty()
                    ? ("任务 [" + task.seq + "] 处于 " + task.state) : task.detail;
            order.state = CraftOrderTask.STATE_BLOCKED.equals(task.state)
                    ? CraftOrder.STATE_BLOCKED : CraftOrder.STATE_FAILED;
            order.lastError = reason;
            if (order.temporary.isEmpty()) order.pointerTaskId = String.valueOf(task.seq);
            order.updatedAt = CraftOrder.iso(now);
            try {
                CraftOrderStore.get().put(order);
            } catch (Throwable ignored) {
            }
        }
    }

    // =====================================================================
    //  CRAFT
    // =====================================================================

    /**
     * CRAFT 任务 PENDING：根目标 ×N = 新做 N 个（不因库存已有 N 而跳过；库存增量 >= count 才算已完成）；
     * 机器物品子树 CRAFT 仍按旧口径（库存已有即可）。否则单任务预检（重新仿真）→ 通过就起生产队列。
     */
    private void startPendingCraft(Minecraft mc, CraftOrder order, CraftOrderTask task, long now) {
        ItemKey target = itemKeyFor(task);
        if (target == null) {
            blockOrder(order, task, "无法解析物品 key: " + CraftOrderUtil.nz(task.itemKey), now, true);
            return;
        }
        int need = Math.max(1, task.count);

        // 1) 抓当前库存 / 站点（和 SimulationUiApi 同一套来源）。
        Map<ItemKey, Integer> stock;
        List<WorldStation> stations;
        BlockPos3 feet;
        try {
            feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            stations = new ArrayList<>(StationRegistry.get().getPlanningStations(mc.theWorld, feet));
            stock = new LinkedHashMap<>(StationRegistry.get().collectAvailableStock(mc.thePlayer));
        } catch (Throwable t) {
            blockOrder(order, task, "预检读取当前库存/站点失败: " + CraftOrderUtil.brief(t), now, true);
            return;
        }

        int have = countStock(stock, target);
        boolean produce = task.root && !"TOP_UP".equals(order.quantityMode);
        need -= produce ? task.produced : have;
        if (need <= 0) {
            completeTask(order,task,"目标已满足，累计产出 " + task.produced + "，当前库存 " + have,now);
            return;
        }
        if (mc.thePlayer.inventory.getFirstEmptyStack() < 0 && !target.isFluid()) {
            boolean room = false;
            for (ItemStack stack : mc.thePlayer.inventory.mainInventory)
                if (stack != null && ItemKeyAdapter.stackMatches(stack,target)
                        && stack.stackSize < stack.getMaxStackSize()) room = true;
            if (!room) {
                blockOrder(order,task,"背包空间不足，请至少清理一个槽位",now,true);
                return;
            }
        }

        // 2) 单任务预检：用当时世界状态重新仿真这个 item ×need（小预算、同步）。
        FeasibilitySimulator.SimulationResult result;
        try {
            List<?> key = java.util.Arrays.asList(need,stock,ItemKey.observationHash(stock),QueuePlanCache.context(
                    ClientWarmupManager.currentSessionGeneration(),InGameRecipeSource.get().getIndexRevision(),
                    StorageAccessConfig.get().getRevision(),RtsI18n.activeLanguageCode(),feet,
                    ItemKeyAdapter.getUniversalFluidCellKey(),stations));
            if (key.equals(task.planKey) && task.simulation != null) result = task.simulation;
            else {
                result = com.rtsforeman.legacy.production.recipe.JointSearch.executionStep(
                        task.frozenStep,need,stock,stations,feet,order.toolPolicy);
                if (result==null) {
                    result = simulateForPreflight(target, need, stock, stations, feet,order.toolPolicy,null);
                }
                if (result != null && result.witness != null && result.status == FeasibilitySimulator.Status.FEASIBLE) {
                    task.planKey = key;
                    task.simulation = result;
                    String plan = RtsCraftTreeAdapter.treeNodeJson(result.witness,"0",new int[1],
                            PREFLIGHT_SERIALIZE_MAX_NODES).toString();
                    if (!plan.equals(task.cachedPlan)) {
                        task.cachedPlan = plan;
                        task.planRevision++;
                        order.addHistory(task,"CHECKING","重新仿真，方案版本 " + task.planRevision + "，剩余 " + need,now);
                    }
                    task.expectedOutput = result.witness.craftedCount;
                }
            }
        } catch (Throwable t) {
            blockOrder(order, task, "单任务预检仿真失败: " + CraftOrderUtil.brief(t), now, true);
            return;
        }
        if (result == null) {
            blockOrder(order, task, "单任务预检仿真没有返回结果。", now, true);
            return;
        }
        if (result.status != FeasibilitySimulator.Status.FEASIBLE) {
            blockOrder(order, task, "单任务预检未通过（" + result.status + "）：" + summaryOf(result), now, true);
            return;
        }
        if (result.hasGatherGaps()) {
            blockOrder(order, task, "单任务预检：仍需先采集缺口材料（自动采集未实现）。" + summaryOf(result), now, true);
            return;
        }
        if (result.hasUnverifiedTools()) {
            blockOrder(order, task, "单任务预检：工具/催化剂未核实（v1 不自动补齐）。" + summaryOf(result), now, true);
            return;
        }

        if (result.ghostCount() > 0) {
            try {
                MesPlan extra = new MesPlan(order.allowMachines,order.toolPolicy);
                extra.dependencies(result.witness);
                insertTemporary(order,task,extra.steps,now);
            } catch (Exception ex) {
                blockOrder(order,task,"临时补建不可行 " + ex.getMessage(),now,true);
            }
            return;
        }

        // 4) 其它自动任务 / 建设订单在跑 → 等（不抢跑）。
        boolean busy;
        try {
            TaskManager tm = TaskManager.get();
            busy = tm.isAutoControlActive() || tm.hasPausedOrSuspendedJob() || tm.isRunningQueue()
                    || BuildOrderManager.get().isBusy();
        } catch (Throwable t) {
            busy = true;
        }
        if (busy) {
            if (setDetail(task, "等待其它自动任务/建设订单空闲…")) persist(order, now);
            return;
        }

        // 根目标：即将真正开始执行 → 记下目标库存基线。只在真正要起队列条目前记录；预检 BLOCKED / busy 等待
        // 都不记，免得期间别人产出的或玩家拿到的目标库存被误算成本任务「已新产出」。
        if (task.root && task.startStock < 0) task.startStock = have;

        // 4b) 整树路线（最初定稿 §4.3）：CRAFT 任务 = 整棵目标树。用 witness 回放出多阶段 ProductionPlan，
        //     再以 prepared plan 启动 —— 和 SimulationUiApi.order() 同一条路（replayWitness →
        //     TaskManager.startQueueEntryWithPreparedPlan），中间子合成 / 批次都在这一个 ProductionJob 里按阶段跑。
        //     （之前是给每个 CRAFT 新建 pinned 单阶段条目 → 中间品各占一条任务、整棵树被拆散。）
        ItemKey cell = null;
        List<?> planContext = null;
        ProductionPlan preparedPlan = null;
        try {
            cell = ItemKeyAdapter.getUniversalFluidCellKey();
            int generation = ClientWarmupManager.currentSessionGeneration();
            planContext = QueuePlanCache.context(generation, InGameRecipeSource.get().getIndexRevision(),
                    StorageAccessConfig.get().getRevision(), RtsI18n.activeLanguageCode(), feet, cell, stations);
        } catch (Throwable t) {
            cell = null;
            planContext = null;
        }
        if (cell != null && planContext != null) {
            try {
                preparedPlan = FeasibilitySimulator.replayWitness(result, stock, stations,
                        InGameRecipeSource.get(), cell, feet, () -> false);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[CraftOrder] 整树 replay 失败: {}",
                        CraftOrderUtil.brief(t));
                preparedPlan = null;
            }
        }
        if (preparedPlan == null || !preparedPlan.success) {
            blockOrder(order,task,"执行复算未通过，请检查配方、工具与容器",now,true);
            return;
        }
        String fuel = SimulationUiApi.checkFurnaceFuel(preparedPlan, stock);
        if (fuel != null) {
            blockOrder(order,task,fuel,now,true);
            return;
        }

        // 5) 建生产队列条目 → 启动（同 autobuild_tree_start / RtsCraftTreeAdapter.startEntry 的路径）。
        ProductionQueue queue = ProductionQueue.get();
        String entryId;
        int index;
        try {
            index = -1;
            entryId = null;
            if (task.refId != null && !task.refId.isEmpty()) {
                index = queue.indexOfEntryId(task.refId);
                if (index >= 0) entryId = task.refId;
            }
            if (index < 0) {
                ItemStack icon = null;
                try {
                    icon = ItemKeyAdapter.toStack(target);
                } catch (Throwable ignored) {
                }
                index = queue.addNewEntryWithPinnedRecipe(target, icon, need, null);
                if (index < 0 || index >= queue.size()) {
                    blockOrder(order, task, "无法创建生产队列条目（目标/数量非法）。", now, false);
                    return;
                }
                entryId = queue.getEntries().get(index).entryId;
            }
        } catch (Throwable t) {
            blockOrder(order, task, "创建生产队列条目失败: " + CraftOrderUtil.brief(t), now, false);
            return;
        }
        if (entryId == null || entryId.isEmpty()) {
            blockOrder(order, task, "生产队列条目没有 entryId。", now, false);
            return;
        }

        task.deliveredAtLaunch = task.produced;
        task.lastInventory = com.rtsforeman.legacy.production.execution.JobRecoveryManager.countTargetInInventory(mc,target);
        task.completedByExecutor = false;
        task.executionError = null;
        task.refId = entryId;
        task.state = CraftOrderTask.STATE_RUNNING;
        task.stateSinceMs = now;
        task.ghostWaitSinceMs = 0L;
        task.detail = "生产队列条目 " + entryId + "（" + need + "）";
        persist(order, now);

        try {
            queue.setSelectedIndex(index);
            if (TaskManager.get().startQueueEntryWithPreparedPlan(index, preparedPlan, stock, planContext)) {
                task.detail = "生产队列条目 " + entryId + "（" + need + "，整树 " + preparedPlan.stages.size() + " 阶段）";
                persist(order, now);
                CraftingUiApi.get().requestQueuePreview();
                return;
            }
        } catch (Throwable t) {
            if (TaskManager.get().isExecutingEntry(queue.findByEntryId(entryId))) return;
            logWarn("执行器启动异常", t);
        }
        blockOrder(order, task, "无法启动已复算的整树方案", now, false);
    }

    /** CRAFT 任务 RUNNING：看 TaskManager 的执行/失败信号和队列条目是否还在。 */
    private void stepRunningCraft(Minecraft mc, CraftOrder order, CraftOrderTask task, long now) {
        ProductionQueue queue = ProductionQueue.get();
        ProductionQueue.QueueEntry entry = null;
        try {
            if (task.refId != null && !task.refId.isEmpty()) entry = queue.findByEntryId(task.refId);
        } catch (Throwable ignored) {
        }

        if (task.executionError != null) {
            String error = task.executionError;
            task.executionError = null;
            blockOrder(order,task,error,now,false);
            return;
        }
        if (entry == null) {
            int have = countStock(StationRegistry.get().collectAvailableStock(mc.thePlayer),itemKeyFor(task));
            int achieved = task.root && !"TOP_UP".equals(order.quantityMode) ? task.produced : have;
            if (achieved >= task.count) completeTask(order,task,"累计产出 " + task.produced + "，库存 " + have,now);
            else blockOrder(order,task,task.completedByExecutor ? "产出不足，重新检查剩余数量" :
                    "生产条目消失且未确认交付",now,false);
            return;
        }

        boolean executing;
        try {
            executing = TaskManager.get().isExecutingEntry(entry);
        } catch (Throwable t) {
            executing = false;
        }
        if (executing) {
            // 玩家自己开着容器界面（背包/创造物品栏）时 TaskManager 会「等待玩家完成容器交互」暂停自动化 ——
            // 这不是卡死，不能算进 CRAFT 的 900s 超时（实测：玩家开着创造物品栏 15 分钟，工单被误判合成超时）。
            try {
                if (TaskManager.get().isWaitingForPlayerContainer()) {
                    task.stateSinceMs = now;
                    return;
                }
            } catch (Throwable ignored) {
            }
            if (now - task.stateSinceMs > CRAFT_TIMEOUT_MS) {
                blockOrder(order, task, "合成超时（" + (CRAFT_TIMEOUT_MS / 1000L) + "s，队列条目 " + task.refId
                        + " 仍在执行），将复核现场。", now, false);
            }
            return;
        }

        // 条目还在、但当前没有在执行它：可能是自动重试 / 重新规划中，或已经失败暂停。
        boolean auto;
        try {
            TaskManager tm = TaskManager.get();
            auto = tm.isAutoControlActive() || tm.isRunningQueue();
        } catch (Throwable t) {
            auto = false;
        }
        if (auto) {
            try {
                if (TaskManager.get().isWaitingForPlayerContainer()) {
                    task.stateSinceMs = now;
                    return;
                }
            } catch (Throwable ignored) {
            }
            if (now - task.stateSinceMs > CRAFT_TIMEOUT_MS) {
                blockOrder(order, task, "合成超时（" + (CRAFT_TIMEOUT_MS / 1000L) + "s，队列条目 " + task.refId
                        + " 未在执行且系统仍忙）。", now, false);
            }
            return;
        }

        TaskReport report = null;
        try {
            report = TaskManager.get().taskReport();
        } catch (Throwable ignored) {
        }
        if (report != null && report.stopped()) {
            String reason = CraftOrderUtil.firstNonEmpty(report.reason(), report.detail(), report.step(), report.heading());
            blockOrder(order, task, "生产失败：" + reason, now, false);
            return;
        }

        int have = 0;
        try {
            have = countStock(StationRegistry.get().collectAvailableStock(mc.thePlayer), itemKeyFor(task));
        } catch (Throwable ignored) {
        }
        int achieved = task.root && !"TOP_UP".equals(order.quantityMode) ? task.produced : have;
        if (achieved >= task.count) {
            completeTask(order,task,"实际达到 " + achieved + "/" + task.count,now);
            return;
        }

        // 刚启动的宽限期内可能还没挂上 pendingPlan / activeJob。
        long elapsed = now - task.stateSinceMs;
        if (elapsed < CRAFT_START_GRACE_MS) return;
        if (elapsed > CRAFT_START_GRACE_MS * 2L) {
            blockOrder(order, task, "生产队列条目未被启动或已停止（无活动任务，条目 " + task.refId
                    + " 仍在队列）；可 retry 或 cancel。", now, false);
        }
    }

    // =====================================================================
    //  PLACE
    // =====================================================================

    /** PLACE 任务 PENDING：校验设备/工作区/已有站点 → BuildOrderManager.submitOrder(count=1)。 */
    private void startPendingPlace(Minecraft mc, CraftOrder order, CraftOrderTask task, long now) {
        String deviceId = CraftOrderUtil.nz(task.deviceId).trim();
        if (deviceId.isEmpty()) {
            try {
                BuildDevice d = BuildDeviceCatalog.get().forMachine(CraftOrderUtil.nz(task.machineId), task.minTier);
                if (d != null) deviceId = d.id;
            } catch (Throwable ignored) {
            }
        }
        BuildDevice device = null;
        try {
            if (!deviceId.isEmpty()) device = BuildDeviceCatalog.get().byId(deviceId);
        } catch (Throwable ignored) {
        }
        if (device == null || !device.enabled) {
            blockOrder(order, task, "PLACE 预检失败：未知或已禁用的设备 "
                    + (deviceId.isEmpty() ? "（任务没有 deviceId）" : deviceId), now, true);
            return;
        }

        // 已有真实可用站点（同 machineId 且 tier >= minTier）→ 无需再放。
        try {
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            List<WorldStation> stations = StationRegistry.get().getPlanningStations(mc.theWorld, feet);
            if (!task.explicitBuild && task.refId == null && hasUsableStation(stations, task.machineId, task.minTier)) {
                completeTask(order, task, "已有可用站点（" + CraftOrderUtil.nz(task.machineName) + "），跳过放置", now);
                return;
            }
        } catch (Throwable ignored) {
        }

        // 工作区：第一个启用的 MACHINES / BOTH 区（与 autobuild_row_build 的自动选区一致）。
        StorageAccessConfig.WorkArea area = null;
        int areaIndex = -1;
        try {
            StorageAccessConfig cfg = StorageAccessConfig.get();
            cfg.ensureLoadedCurrent();
            java.util.List<StorageAccessConfig.WorkArea> waList = cfg.getWorkAreas();
            for (int wi = 0; wi < waList.size(); wi++) {
                StorageAccessConfig.WorkArea wa = waList.get(wi);
                if (task.explicitBuild && wi != task.areaIndex) continue;
                if (task.explicitBuild && wa != null && !MesPlan.identity(wa).equals(task.areaIdentity)) continue;
                if (wa != null && BuildOrderManager.isMachineArea(wa)) {
                    area = wa;
                    areaIndex = wi;
                    break;
                }
            }
        } catch (Throwable t) {
            blockOrder(order, task, "PLACE 预检读取工作区失败: " + CraftOrderUtil.brief(t), now, true);
            return;
        }
        if (area == null) {
            blockOrder(order, task, "PLACE 预检失败：缺工作区（没有启用的 MACHINES/BOTH 工作区）", now, true);
            return;
        }

        if (task.refId != null && !task.refId.isEmpty()) {
            BuildOrder old = BuildOrderManager.get().findOrder(task.refId);
            if (old == null || old.getState() == BuildOrder.State.CANCELLED) {
                blockOrder(order,task,"建设引用失效，无法安全重建，请核对现场",now,true);
                return;
            }
            if ((old.getState() == BuildOrder.State.FAILED || old.getState() == BuildOrder.State.POWER_BLOCKED)
                    && !BuildOrderManager.get().retryOrder(task.refId)) {
                blockOrder(order,task,"原建设订单无法继续 " + old.getLastError(),now,false);
                return;
            }
            task.state = CraftOrderTask.STATE_RUNNING;
            task.stateSinceMs = now;
            persist(order,now);
            return;
        }

        // 有其它自动动作 / 建设订单在跑 → 等。
        boolean busy;
        try {
            TaskManager tm = TaskManager.get();
            busy = BuildOrderManager.get().isBusy() || tm.isAutoControlActive() || tm.isRunningQueue()
                    || tm.hasPausedOrSuspendedJob();
        } catch (Throwable t) {
            busy = true;
        }
        if (busy) {
            if (setDetail(task, "等待其它自动任务/建设订单空闲…")) persist(order, now);
            return;
        }

        // 有「布局策略」的设备（GT 单方块等）：必须走工作排（按排 / 槽位复用 / 供能设备 / 线缆 / 多层…），
        // 不能走 BatchSitePlanner 的 AUTO 散点（实测会把蒸汽提取机放到两排之间的空地上，不进已有排也不会接供能与线缆）。
        boolean hasRowPolicy = false;
        try {
            hasRowPolicy = com.rtsforeman.legacy.building.construction.RowLayoutPolicies.forDevice(device) != null;
        } catch (Throwable ignored) {
        }
        JsonObject options = task.buildOptions == null ? new JsonObject()
                : new com.google.gson.JsonParser().parse(task.buildOptions).getAsJsonObject();
        options.addProperty("areaIndex",areaIndex);
        options.addProperty("count",Math.max(1,task.count));
        options.addProperty("deviceId",device.id);
        try {
            MesPlan live = new MesPlan(order.allowMachines,order.toolPolicy);
            live.build(options, task.machineId, task.minTier, task.explicitBuild);
            CraftOrderTask placement = live.steps.remove(live.steps.size()-1);
            if (!placement.cachedPlan.equals(task.cachedPlan)) {
                task.cachedPlan = placement.cachedPlan;
                task.planRevision++;
                order.addHistory(task,"CHECKING","建设布局修订 " + task.planRevision,now);
            }
            if (!live.steps.isEmpty()) {
                insertTemporary(order,task,live.steps,now);
                return;
            }
        } catch (Exception e) {
            blockOrder(order,task,"建设复核失败 " + e.getMessage(),now,true);
            return;
        }
        if (hasRowPolicy) {
            JsonObject rr = null;
            try {
                rr = com.rtsforeman.legacy.ai.MesRows.submit(options);
            } catch (Throwable t) {
                rr = null;
            }
            String rowOrderId = "";
            if (rr != null && rr.has("ok") && rr.get("ok").getAsBoolean() && rr.has("orderId")
                    && !rr.get("orderId").isJsonNull()) {
                rowOrderId = CraftOrderUtil.nz(rr.get("orderId").getAsString());
            }
            if (rowOrderId.isEmpty()) {
                String why = rr != null && rr.has("error") ? CraftOrderUtil.nz(rr.get("error").getAsString()) : "无 orderId";
                blockOrder(order, task, "按布局策略下工作排建设订单失败: " + why, now, false);
                return;
            }
            task.refId = rowOrderId;
            task.state = CraftOrderTask.STATE_RUNNING;
            task.stateSinceMs = now;
            task.ghostWaitSinceMs = 0L;
            String areaLabelRow = area.region() == null ? "" : CraftOrderUtil.nz(area.region().label);
            task.detail = "工作排建设订单 " + rowOrderId
                    + (rr.has("reusedSlots") ? "（复用槽 " + rr.get("reusedSlots").getAsInt() + "）" : "")
                    + (areaLabelRow.isEmpty() ? "" : " @ " + areaLabelRow);
            persist(order, now);
            try {
                ClientWarmupManager.get().requestStationScan(mc);
            } catch (Throwable ignored) {
            }
            try {
                GtnhRtsMod.LOG.info("[CraftOrder] {} [{}] PLACE {} ({}) -> ROW build order {} in area '{}' ({}: {})",
                        order.id, task.seq, task.machineName, device.id, rowOrderId, areaLabelRow,
                        com.rtsforeman.legacy.building.construction.RowLayoutPolicies.forDevice(device).id(),
                        task.detail);
            } catch (Throwable ignored) {
            }
            return;
        }

        BuildOrder bo;
        try {
            JsonObject submitted = com.rtsforeman.legacy.ai.MesRows.submit(options);
            bo = submitted.has("order") ? BuildOrderManager.get().findOrder(
                    submitted.getAsJsonObject("order").get("id").getAsString()) : null;
        } catch (Throwable t) {
            blockOrder(order, task, "提交建设订单失败: " + CraftOrderUtil.brief(t), now, false);
            return;
        }
        if (bo == null) {
            blockOrder(order, task, "提交建设订单失败（不在世界 / 设备禁用 / 订单已达上限）。", now, false);
            return;
        }

        task.refId = bo.id;
        task.state = CraftOrderTask.STATE_RUNNING;
        task.stateSinceMs = now;
        task.ghostWaitSinceMs = 0L;
        String areaLabel = area.region() == null ? "" : CraftOrderUtil.nz(area.region().label);
        task.detail = "建设订单 " + bo.id + (areaLabel.isEmpty() ? "" : " @ " + areaLabel);
        persist(order, now);

        try {
            ClientWarmupManager.get().requestStationScan(mc);
        } catch (Throwable ignored) {
        }
        try {
            GtnhRtsMod.LOG.info("[CraftOrder] {} [{}] PLACE {} ({}) -> build order {} in area '{}'",
                    order.id, task.seq, task.machineName, device.id, bo.id, areaLabel);
        } catch (Throwable ignored) {
        }
    }

    /** PLACE 任务 RUNNING：看 BuildOrder 状态（DONE / FAILED / CANCELLED / POWER_BLOCKED / 超时）。 */
    private void stepRunningPlace(Minecraft mc, CraftOrder order, CraftOrderTask task, long now) {
        BuildOrder bo = null;
        if (task.refId != null && !task.refId.isEmpty()) {
            try {
                bo = BuildOrderManager.get().findOrder(task.refId);
            } catch (Throwable ignored) {
            }
        }
        if (bo == null) {
            if (task.refId == null || task.refId.isEmpty()) {
                task.state = CraftOrderTask.STATE_PENDING;
                task.stateSinceMs = 0L;
                task.ghostWaitSinceMs = now;
                task.detail = "建设订单引用已丢失，重新预检";
                persist(order, now);
                return;
            }
            blockOrder(order, task, "建设订单不存在（可能已被移除）: " + task.refId, now, false);
            return;
        }

        BuildOrder.State st = bo.getState();
        if (st == BuildOrder.State.DONE) {
            String pending = MesReadiness.check(mc,bo,task);
            if (pending != null) {
                ClientWarmupManager.get().requestStationScan(mc);
                blockOrder(order,task,pending,now,true);
                return;
            }
            String pos = "";
            try {
                if (bo.getStationPos() != null) pos = " @" + bo.getStationPos();
            } catch (Throwable ignored) {
            }
            String mname = CraftOrderUtil.nz(task.machineName);
            completeTask(order, task, "已放置 " + (mname.isEmpty() ? "机器" : mname) + pos, now);
            try {
                ClientWarmupManager.get().requestStationScan(mc);
            } catch (Throwable ignored) {
            }
            return;
        }
        if (st == BuildOrder.State.FAILED) {
            boolean noSurface = bo.getStage() == BuildOrder.Stage.FLATTEN
                    && bo.getPlanSkip() == bo.box.columnCount();
            blockOrder(order, task, "建设失败：" + CraftOrderUtil.firstNonEmpty(bo.getLastError(), bo.getDetail(),
                    "BuildOrder FAILED"), now, false, !noSurface);
            return;
        }
        if (st == BuildOrder.State.CANCELLED) {
            blockOrder(order, task, "建设订单被取消: " + task.refId, now, false);
            return;
        }
        if (st == BuildOrder.State.POWER_BLOCKED) {
            String d = "机器已放置，自动供电受阻：" + CraftOrderUtil.firstNonEmpty(bo.getDetail(),
                    bo.getPowerWarning(), "POWER_BLOCKED");
            blockOrder(order,task,d,now,true);
            return;
        }
        if (now - task.stateSinceMs > PLACE_TIMEOUT_MS) {
            blockOrder(order, task, "放置超时（" + (PLACE_TIMEOUT_MS / 1000L) + "s，建设订单状态 " + st
                    + "，订单 " + task.refId + " 仍在进行；可稍后 retry 或 cancel）。", now, false);
        }
    }

    // =====================================================================
    //  状态变更（都会落盘 + 写 history）
    // =====================================================================

    /** 任务成功：DONE + history + 指针推进到下一个未完成任务（没有则整单 DONE）。 */
    private void insertTemporary(CraftOrder order,CraftOrderTask parent,List<CraftOrderTask> steps,long now) {
        if (steps.isEmpty() || order.temporary.size()+steps.size() > 64 || ++parent.repairAttempts > 3)
            throw new IllegalStateException("临时补建重复或超出上限");
        for (CraftOrderTask t : steps) {
            t.seq = parent.seq;
            t.origin = CraftOrderTask.ORIGIN_REPAIR;
            t.parentKey = parent.itemKey;
            order.addHistory(t,"PENDING","临时补建 " + t.title,now);
        }
        order.temporary.addAll(0,steps);
        parent.planKey = null;
        persist(order,now);
    }

    private void completeTask(CraftOrder order, CraftOrderTask task, String detail, long now) {
        String d = CraftOrderUtil.oneLine(detail, 500);
        task.state = CraftOrderTask.STATE_DONE;
        task.detail = d;
        task.refId = null;
        task.stateSinceMs = 0L;
        task.ghostWaitSinceMs = 0L;
        order.addHistory(task, CraftOrderTask.STATE_DONE, d, now);

        order.retryAt = 0;
        task.retries = 0;
        task.simulation = null;
        task.planKey = null;
        if (order.temporary.remove(task)) {
            persist(order,now);
            return;
        }
        CraftOrderTask next = order.nextUnfinishedAfter(task.seq);
        if (next == null) {
            order.pointerTaskId = "-1";
            order.state = CraftOrder.STATE_DONE;
            order.lastError = "";
        } else {
            order.pointerTaskId = String.valueOf(next.seq);
        }
        order.updatedAt = CraftOrder.iso(now);
        try {
            CraftOrderStore.get().put(order);
        } catch (Throwable ignored) {
        }
        try {
            GtnhRtsMod.LOG.info("[CraftOrder] {} [{}] {} DONE: {}{}", order.id, task.seq, task.kind, d,
                    next == null ? " → order DONE" : " → next [" + next.seq + "]");
        } catch (Throwable ignored) {
        }
    }

    /**
     * 任务失败/阻塞：写 detail + history，工单进入 BLOCKED（预检类）或 FAILED（执行类），指针停在当前任务。
     *
     * @param preflight true = BLOCKED（预检不可行 / 缺工作区 / 缺设备），false = FAILED（执行失败 / 超时）
     */
    private void blockOrder(CraftOrder order, CraftOrderTask task, String reason, long now, boolean preflight) {
        blockOrder(order, task, reason, now, preflight, true);
    }

    private void blockOrder(CraftOrder order, CraftOrderTask task, String reason, long now, boolean preflight,
                            boolean retryable) {
        String r = CraftOrderUtil.oneLine(reason, 700);
        if (CraftOrderTask.KIND_CRAFT.equals(task.kind) && task.refId != null) {
            TaskManager.get().discardProductionEntry(task.refId);
            task.refId = null;
        }
        task.stateSinceMs = task.ghostWaitSinceMs = 0;
        task.planKey = null;
        task.detail = r;
        order.lastError = r;
        if (preflight) {
            task.state = CraftOrderTask.STATE_BLOCKED;
            order.state = CraftOrder.STATE_BLOCKED;
            order.recheckAt = now + 30000;
            try { order.blockedSnapshot = snapshot(Minecraft.getMinecraft()); }
            catch (Exception ignored) { order.blockedSnapshot = 0; }
        } else if (retryable && task.retries < 3) {
            long delay = new long[]{1000,3000,5000}[task.retries++];
            order.retryAt = now + delay;
            nextTickAtMs = order.retryAt;
            task.state = CraftOrderTask.STATE_PENDING;
            order.state = CraftOrder.STATE_ACTIVE;
            task.detail = r = r + "，" + delay/1000 + " 秒后第 " + task.retries + " 次重试";
        } else {
            task.state = CraftOrderTask.STATE_FAILED;
            order.state = CraftOrder.STATE_FAILED;
        }
        order.updatedAt = CraftOrder.iso(now);
        order.addHistory(task, task.state, r, now);
        try {
            CraftOrderStore.get().put(order);
        } catch (Throwable ignored) {
        }
        try {
            GtnhRtsMod.LOG.warn("[CraftOrder] {} [{}] {} {}: {}", order.id, task.seq, task.kind, task.state, r);
        } catch (Throwable ignored) {
        }
    }

    private void persist(CraftOrder order, long now) {
        order.updatedAt = CraftOrder.iso(now);
        try {
            CraftOrderStore.get().put(order);
        } catch (Throwable ignored) {
        }
    }

    private static boolean setDetail(CraftOrderTask task, String text) {
        String t = CraftOrderUtil.oneLine(text, 500);
        if (t.equals(task.detail == null ? "" : task.detail)) return false;
        task.detail = t;
        return true;
    }

    // =====================================================================
    //  helpers
    // =====================================================================

    /** 任务 itemKey → 本地化 ItemKey（解析失败返回 null，不抛异常）。 */
    private static ItemKey itemKeyFor(CraftOrderTask task) {
        if (task == null || task.itemKey == null || task.itemKey.trim().isEmpty()) return null;
        try {
            ItemKey key = ItemKey.fromCanonicalKey(task.itemKey.trim());
            if (key == null) return null;
            try {
                ItemKey localized = RtsCraftTreeAdapter.localizeItem(key);
                if (localized != null) key = localized;
            } catch (Throwable ignored) {
            }
            return key;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int countStock(Map<ItemKey, Integer> stock, ItemKey target) {
        if (stock == null || target == null) return 0;
        int total = 0;
        try {
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                if (e == null || e.getKey() == null || e.getValue() == null) continue;
                if (e.getKey().equals(target)) total += e.getValue();
            }
        } catch (Throwable ignored) {
        }
        return total;
    }

    /** 是否已有一台「真的能用」的同类机器（和仿真器同一个判定：WorldStation.supportsMachine）。 */
    private static boolean hasUsableStation(List<WorldStation> stations, String machineId, int minTier) {
        if (stations == null || machineId == null || machineId.trim().isEmpty()) return false;
        String want = machineId.trim();
        int tier = Math.max(0, minTier);
        for (WorldStation s : stations) {
            if (s == null) continue;
            try {
                if (s.supportsMachine(want, tier)) return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static String summaryOf(FeasibilitySimulator.SimulationResult result) {
        if (result == null) return "";
        String s = result.summary == null ? "" : result.summary;
        if (s.isEmpty() && result.gaps != null && !result.gaps.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            int shown = 0;
            for (FeasibilitySimulator.Gap g : result.gaps) {
                if (g == null || shown++ >= 3) break;
                if (sb.length() > 0) sb.append("；");
                sb.append(g.toString());
            }
            s = sb.toString();
        }
        return CraftOrderUtil.oneLine(s, 400);
    }

    /** 单任务预检：复制 SimulationUiApi.request 的上下文抓取与 Options 设置，小预算同步仿真。 */
    static FeasibilitySimulator.SimulationResult simulateForPreflight(ItemKey target, int count,
                                                                             Map<ItemKey, Integer> stock,
                                                                             List<WorldStation> stations,
                                                                             BlockPos3 feet, ToolPolicy policy, ToolLedger tools) {
        GatherableResources resources;
        try {
            resources = GatherableResources.reload();
        } catch (Throwable t) {
            try {
                resources = GatherableResources.get();
            } catch (Throwable t2) {
                resources = null;
            }
        }
        FeasibilitySimulator.Options opts = new FeasibilitySimulator.Options();
        int configuredTier = RtsConfig.simulationMaxVoltageTier;
        opts.maxVoltageTier = configuredTier < 0
                ? SimulationUiApi.inferVoltageTier(stations)
                : Math.max(0, Math.min(9, configuredTier));
        Set<String> accessible = new LinkedHashSet<>();
        try {
            String[] dims = RtsConfig.normalizeSimulationDimensions(RtsConfig.simulationDimensions);
            if (dims != null) {
                for (String dim : dims) {
                    if (dim != null && !dim.trim().isEmpty()) accessible.add(dim.trim());
                }
            }
        } catch (Throwable ignored) {
        }
        opts.accessibleDimensions = accessible;
        opts.gatherProvider = FeasibilitySimulator.gatherProvider(resources);
        opts.maxTimeMs = PREFLIGHT_MAX_TIME_MS;
        opts.maxNodes = PREFLIGHT_MAX_NODES;
        opts.origin = feet;
        opts.craftGoal = true;
        opts.policy = policy;
        opts.toolLedger = tools;
        return FeasibilitySimulator.simulate(target, count, stock, stations, InGameRecipeSource.get(), opts,
                () -> false);
    }

    private static void logWarn(String msg, Throwable t) {
        try {
            GtnhRtsMod.LOG.warn("[CraftOrder] {}: {}", msg, CraftOrderUtil.brief(t));
        } catch (Throwable ignored) {
        }
    }
}
