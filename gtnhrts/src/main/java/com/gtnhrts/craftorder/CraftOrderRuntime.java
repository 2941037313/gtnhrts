package com.gtnhrts.craftorder;

import com.google.gson.JsonObject;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.SimulationUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.building.construction.BatchSitePlanner;
import com.gtnhrts.building.construction.BuildDevice;
import com.gtnhrts.building.construction.BuildDeviceCatalog;
import com.gtnhrts.building.construction.BuildOrder;
import com.gtnhrts.building.construction.BuildOrderManager;
import com.gtnhrts.building.construction.BuildOrderStore;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.external.RtsCraftTreeAdapter;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.production.recipe.FeasibilitySimulator;
import com.gtnhrts.production.recipe.GatherableResources;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.QueuePlanCache;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.workflow.WorkflowGate;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 合成树工单的 S3 执行循环（最小可用骨架；docs/2026-12-24-craftorder-contract.md §3）。
 *
 * <p>由 lead 的客户端 tick 钩子调用（例如 {@code TaskManager.onClientTick} 末尾）：
 * {@code CraftOrderRuntime.tick(mc)}（或 {@code CraftOrderRuntime.get().tick(mc)}）。</p>
 *
 * <p>行为：</p>
 * <ul>
 *   <li>一次只推进第一条 ACTIVE 工单的当前 seq（串行）；新动作前检查 {@link WorkflowGate#allows(long)}，
 *       门控关闭 / 自动档未空闲时只等待（已经在 RUNNING 的任务继续监视，不会卡住状态）。</li>
 *   <li><b>CRAFT</b>：单任务预检（当前库存 / 站点重新 {@link FeasibilitySimulator#simulate}，小预算）
 *       → 通过后 {@code replayWitness} 出整棵树的<b>多阶段</b> {@code ProductionPlan} → 建 ProductionQueue entry →
 *       {@code TaskManager.startQueueEntryWithPreparedPlan(...)}（整树一次交给 ProductionJob；回退
 *       {@code CraftingUiApi.startQueueEntry(idx)}）；
 *       监视 {@code TaskManager.isExecutingEntry}；条目被移除 → DONE；{@code TaskManager.taskReport()}
 *       FAILED/HELD → FAILED；超时 → FAILED。</li>
 *   <li><b>PLACE</b>：预检设备（{@link BuildDeviceCatalog#byId}）、工作区（启用的 MACHINES/BOTH）、
 *       是否已有可用站点；通过后 {@link BuildOrderManager#submitOrder} count=1、facing=工作区朝向；
 *       监视 {@link BuildOrderManager#findOrder} → DONE；FAILED/CANCELLED → FAILED；超时 → FAILED。</li>
 *   <li>预检失败（不可行 / 缺工作区 / 缺设备 / 预检仍有待建机器且宽限超时）→ 任务 BLOCKED、工单 BLOCKED，
 *       原因写进 {@code detail / lastError} 并追加 history；执行期失败 → 任务 FAILED、工单 FAILED。
 *       不自动插入修复任务（最小实现）；用 {@code retry(id)} 回到 ACTIVE 重试当前任务。</li>
 *   <li>所有异常都在 {@link #tickInternal(Minecraft)} 内被 catch（含 Throwable），绝不打断 tick。</li>
 * </ul>
 *
 * <p>注意：{@code CraftOrderTask.refId / stateSinceMs / ghostWaitSinceMs} 是 transient（不落盘），
 * 重启后 RUNNING 任务会尝试按目标/数量认领正在执行的队列条目，认不到就退回 PENDING 重新预检。</p>
 */
public final class CraftOrderRuntime {
    private static final CraftOrderRuntime INSTANCE = new CraftOrderRuntime();

    /** 轮询间隔：普通状态检查 / 空闲扫描。 */
    private static final long POLL_INTERVAL_MS = 1500L;
    /** 门控暂时不放行 / 忙等待时的重试间隔。 */
    private static final long GATED_POLL_MS = 500L;
    private static final long IDLE_POLL_MS = 1500L;

    /** 单任务预检仿真的小预算（在主线程同步跑，别太久）。 */
    private static final long PREFLIGHT_MAX_TIME_MS = 1200L;
    private static final int PREFLIGHT_MAX_NODES = 3000;
    private static final int PREFLIGHT_SERIALIZE_MAX_NODES = 4000;

    /** 预检仍看到 ghost 机器时，等待前序 PLACE 生效 / 站点登记的宽限。 */
    private static final long GHOST_WAIT_TIMEOUT_MS = 30_000L;
    /** 启动后多久仍无执行迹象就认为队列条目没跑起来。 */
    private static final long CRAFT_START_GRACE_MS = 20_000L;
    private static final long CRAFT_TIMEOUT_MS = 15L * 60L * 1000L;
    private static final long PLACE_TIMEOUT_MS = 20L * 60L * 1000L;

    private long nextTickAtMs;

    private CraftOrderRuntime() {}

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
                cur = order.currentTask();
            } catch (Throwable ignored) {
            }
            boolean running = cur != null && CraftOrderTask.STATE_RUNNING.equals(cur.state);
            boolean allowed = true;
            try {
                allowed = WorkflowGate.get().allows(now);
            } catch (Throwable t) {
                allowed = false;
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

    /** 当前世界下第一条 ACTIVE 工单（worldKey 不匹配的旧世界工单跳过，避免串台执行）。 */
    private CraftOrder pickActiveOrder(Minecraft mc) {
        String curWorld = null;
        try {
            curWorld = BuildOrderStore.currentWorldKey(mc);
        } catch (Throwable ignored) {
        }
        try {
            for (CraftOrder o : CraftOrderStore.get().list()) {
                if (o == null || !CraftOrder.STATE_ACTIVE.equals(o.state)) continue;
                if (o.tasks == null || o.tasks.isEmpty()) continue;
                String wk = o.worldKey;
                if (wk != null && !wk.isEmpty() && !"unknown".equals(wk)
                        && curWorld != null && !curWorld.isEmpty() && !wk.equals(curWorld)) {
                    continue;
                }
                return o;
            }
        } catch (Throwable t) {
            logWarn("pickActiveOrder failed", t);
        }
        return null;
    }

    private void stepOrder(Minecraft mc, CraftOrder order, long now, boolean allowed) {
        CraftOrderTask task = null;
        try {
            task = order.currentTask();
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
            order.pointerTaskId = String.valueOf(task.seq);
            order.updatedAt = CraftOrder.iso(now);
            try {
                CraftOrderStore.get().put(order);
            } catch (Throwable ignored) {
            }
        }

        if (task.state == null || task.state.isEmpty()) task.state = CraftOrderTask.STATE_PENDING;

        if (CraftOrderTask.STATE_PENDING.equals(task.state)) {
            if (!allowed) return;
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
            order.pointerTaskId = String.valueOf(task.seq);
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
        if (task.root) {
            // 根目标 ×N = 新做 N 个（「目标是合成，不是合成到」）：库存已有 N 也不跳过，只看本任务已新产出多少。
            int produced = task.startStock >= 0 ? Math.max(0, have - task.startStock) : 0;
            if (produced >= need) {
                completeTask(order, task, "已新合成 " + produced + "/" + need + "，无需再生产", now);
                return;
            }
        } else if (have >= need) {
            // 机器物品子树 CRAFT：库存已有即可（旧口径），不额外多造机器。
            completeTask(order, task, "库存已满足（" + have + "/" + need + "），跳过生产", now);
            return;
        }

        // 2) 单任务预检：用当时世界状态重新仿真这个 item ×need（小预算、同步）。
        FeasibilitySimulator.SimulationResult result;
        try {
            result = simulateForPreflight(target, need, stock, stations, feet);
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

        // 3) 预检见证里若还有 ghost（缺机器）→ 等前序 PLACE 生效 / 站点登记；超时则报 BLOCKED。
        boolean ghost = false;
        try {
            JsonObject wj = RtsCraftTreeAdapter.treeNodeJson(result.witness, "0", new int[1],
                    PREFLIGHT_SERIALIZE_MAX_NODES);
            ghost = CraftOrderPlanner.containsGhost(wj);
        } catch (Throwable ignored) {
        }
        if (ghost) {
            long waited = task.ghostWaitSinceMs > 0L ? Math.max(0L, now - task.ghostWaitSinceMs) : 0L;
            if (waited > GHOST_WAIT_TIMEOUT_MS) {
                blockOrder(order, task,
                        "单任务预检仍需待建机器（已等 " + (waited / 1000L) + "s）：前序放置任务可能未生效或站点未登记；"
                                + "可 retry 重试本任务。", now, true);
                return;
            }
            boolean changed = setDetail(task, "单任务预检：等待前序机器就绪（预检仍有待建机器，已等 "
                    + (waited / 1000L) + "s）");
            if (changed) persist(order, now);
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
                GtnhRtsMod.LOG.warn("[CraftOrder] 整树 replay 失败，回退单任务预检路径: {}",
                        CraftOrderUtil.brief(t));
                preparedPlan = null;
            }
        }
        if (preparedPlan != null && !preparedPlan.success) preparedPlan = null;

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

        task.refId = entryId;
        task.state = CraftOrderTask.STATE_RUNNING;
        task.stateSinceMs = now;
        task.ghostWaitSinceMs = 0L;
        task.detail = "生产队列条目 " + entryId + "（" + need + "）";
        persist(order, now);

        if (preparedPlan != null) {
            // 整树 plan 启动（第一步）：TaskManager 会核对新鲜度后直接用 preparedPlan 跑 ProductionJob。
            boolean startedPrepared = false;
            try {
                queue.setSelectedIndex(index);
                startedPrepared = TaskManager.get().startQueueEntryWithPreparedPlan(index, preparedPlan, stock,
                        planContext);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[CraftOrder] 以整树 plan 启动失败，回退普通启动: {}",
                        CraftOrderUtil.brief(t));
            }
            if (startedPrepared) {
                try {
                    int stageCount = preparedPlan.stages == null ? 0 : preparedPlan.stages.size();
                    GtnhRtsMod.LOG.info("[CraftOrder] {} [{}] CRAFT {} x{} -> queue entry {}（整树 plan，{} 阶段）",
                            order.id, task.seq, task.itemKey, need, entryId, stageCount);
                    task.detail = "生产队列条目 " + entryId + "（" + need + "，整树 " + stageCount + " 阶段）";
                    persist(order, now);
                    try {
                        CraftingUiApi.get().requestQueuePreview();
                    } catch (Throwable ignored) {
                    }
                } catch (Throwable ignored) {
                }
                return;
            }
        }

        UiActionResult res;
        try {
            res = CraftingUiApi.get().startQueueEntry(index);
        } catch (Throwable t) {
            res = null;
        }
        if (res == null || !res.ok) {
            // 启动失败：把刚建的队列条目清掉，别留垃圾条目。
            try {
                if (queue.indexOfEntryId(entryId) >= 0) TaskManager.get().discardProductionEntry(entryId);
            } catch (Throwable ignored) {
            }
            task.refId = null;
            String why = res == null ? "startQueueEntry 无返回"
                    : CraftOrderUtil.firstNonEmpty(res.message, res.code, "startQueueEntry 返回失败");
            blockOrder(order, task, "启动生产队列失败: " + why, now, false);
            return;
        }

        try {
            GtnhRtsMod.LOG.info("[CraftOrder] {} [{}] CRAFT {} x{} -> queue entry {}",
                    order.id, task.seq, task.itemKey, need, entryId);
        } catch (Throwable ignored) {
        }
    }

    /** CRAFT 任务 RUNNING：看 TaskManager 的执行/失败信号和队列条目是否还在。 */
    private void stepRunningCraft(Minecraft mc, CraftOrder order, CraftOrderTask task, long now) {
        ProductionQueue queue = ProductionQueue.get();
        ProductionQueue.QueueEntry entry = null;
        try {
            if (task.refId != null && !task.refId.isEmpty()) entry = queue.findByEntryId(task.refId);
        } catch (Throwable ignored) {
        }

        // 重启后 transient refId 丢失：尝试认领一个正在执行的、同目标同数量的队列条目。
        if (entry == null && (task.refId == null || task.refId.isEmpty())) {
            ItemKey target = itemKeyFor(task);
            if (target != null) {
                try {
                    for (ProductionQueue.QueueEntry e : queue.getEntries()) {
                        if (e == null || e.target == null) continue;
                        if (e.target.equals(target) && e.getCount() == Math.max(1, task.count)
                                && TaskManager.get().isExecutingEntry(e)) {
                            entry = e;
                            task.refId = e.entryId;
                            persist(order, now);
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        if (entry == null) {
            if (task.refId == null || task.refId.isEmpty()) {
                // 认领不到任何在跑条目：退回 PENDING 重新预检。
                task.state = CraftOrderTask.STATE_PENDING;
                task.stateSinceMs = 0L;
                task.ghostWaitSinceMs = now;
                task.detail = "生产队列引用已丢失，重新预检";
                persist(order, now);
                return;
            }
            // 条目不见了：TaskManager 只在 COMPLETED（或用户手动移除）时删除队列条目。
            int have = 0;
            try {
                have = countStock(StationRegistry.get().collectAvailableStock(mc.thePlayer), itemKeyFor(task));
            } catch (Throwable ignored) {
            }
            String doneDetail;
            if (task.root) {
                int base = task.startStock >= 0 ? task.startStock : have;
                int produced = Math.max(0, have - base);
                doneDetail = "生产队列已完成（条目已移除；已新合成 " + produced + "/" + Math.max(1, task.count)
                        + "，当前库存 " + have + "）";
            } else {
                doneDetail = "生产队列已完成（条目已移除；当前库存 " + have + "/" + Math.max(1, task.count) + "）";
            }
            completeTask(order, task, doneDetail, now);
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
                        + " 仍在执行）；任务未取消，可稍后 retry 或 cancel。", now, false);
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
        int doneCount;
        String doneLabel;
        if (task.root) {
            int base = task.startStock >= 0 ? task.startStock : have;
            doneCount = Math.max(0, have - base);
            doneLabel = "已新合成 " + doneCount + "/" + Math.max(1, task.count) + "，视为完成";
        } else {
            doneCount = have;
            doneLabel = "库存已满足（" + have + "/" + Math.max(1, task.count) + "），视为完成";
        }
        if (doneCount >= Math.max(1, task.count)) {
            completeTask(order, task, doneLabel, now);
            return;
        }
        try {
            ProductionPlan lp = entry.getLastPlan();
            if (lp != null && lp.success) {
                completeTask(order, task, "生产计划已完成（lastPlan.success）", now);
                return;
            }
        } catch (Throwable ignored) {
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
            if (hasUsableStation(stations, task.machineId, task.minTier)) {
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
            hasRowPolicy = com.gtnhrts.building.construction.RowLayoutPolicies.forDevice(device) != null;
        } catch (Throwable ignored) {
        }
        if (hasRowPolicy) {
            JsonObject rr = null;
            try {
                rr = com.gtnhrts.ai.RowBuildApi.rowBuildFor(areaIndex, device.id, 1);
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
                        com.gtnhrts.building.construction.RowLayoutPolicies.forDevice(device).id(),
                        task.detail);
            } catch (Throwable ignored) {
            }
            return;
        }

        BuildOrder bo;
        try {
            String facing = area.facingOrDefault() == null ? "" : area.facingOrDefault().name();
            bo = BuildOrderManager.get().submitOrder(area, device, 1, BatchSitePlanner.Layout.AUTO, null, "",
                    Math.max(0, task.minTier), BuildOrder.STRUCTURE_MODE_AUTO, facing, false);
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
            blockOrder(order, task, "建设失败：" + CraftOrderUtil.firstNonEmpty(bo.getLastError(), bo.getDetail(),
                    "BuildOrder FAILED"), now, false);
            return;
        }
        if (st == BuildOrder.State.CANCELLED) {
            blockOrder(order, task, "建设订单被取消: " + task.refId, now, false);
            return;
        }
        if (st == BuildOrder.State.POWER_BLOCKED) {
            String d = "机器已放置，自动供电受阻：" + CraftOrderUtil.firstNonEmpty(bo.getDetail(),
                    bo.getPowerWarning(), "POWER_BLOCKED");
            if (setDetail(task, d)) persist(order, now);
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
    private void completeTask(CraftOrder order, CraftOrderTask task, String detail, long now) {
        String d = CraftOrderUtil.oneLine(detail, 500);
        task.state = CraftOrderTask.STATE_DONE;
        task.detail = d;
        task.refId = null;
        task.stateSinceMs = 0L;
        task.ghostWaitSinceMs = 0L;
        order.addHistory(task, CraftOrderTask.STATE_DONE, d, now);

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
        String r = CraftOrderUtil.oneLine(reason, 700);
        task.state = preflight ? CraftOrderTask.STATE_BLOCKED : CraftOrderTask.STATE_FAILED;
        task.detail = r;
        task.refId = null;
        task.stateSinceMs = 0L;
        task.ghostWaitSinceMs = 0L;
        order.state = preflight ? CraftOrder.STATE_BLOCKED : CraftOrder.STATE_FAILED;
        order.lastError = r;
        order.pointerTaskId = String.valueOf(task.seq);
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
    private static FeasibilitySimulator.SimulationResult simulateForPreflight(ItemKey target, int count,
                                                                             Map<ItemKey, Integer> stock,
                                                                             List<WorldStation> stations,
                                                                             BlockPos3 feet) {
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
