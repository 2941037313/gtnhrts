package com.rtsforeman.legacy.building.maintenance;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.building.construction.BuildDevice;
import com.rtsforeman.legacy.building.construction.BuildOrder;
import com.rtsforeman.legacy.building.construction.BuildOrderManager;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.ui.island.MuoniumIslandBridge;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.WorldStation;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEHatchMaintenance;
import net.minecraft.client.Minecraft;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * S5 P1：维护巡检的客户端单例（{@code @SubscribeEvent onClientTick}，由 ClientEventRegistrar 自动注册）。
 *
 * <p>职责：按 world+dim 载入/保存 {@link StationWatch}、把到期的目标轮转分批做浅层巡检
 * （{@link MaintenanceInspector} → {@link MaintenanceRules#observe}）、在自动化空闲时排程一次深层探测、
 * 告警去重、重建 {@link MaintenanceSnapshot} 供遥测/外部 API 读取。</p>
 *
 * <p><b>P2</b>：浅层巡检仍是纯只读；深层探测与维修只在完全空闲时通过 {@link TaskManager} 串行执行
 * {@link MultiblockMaintenanceAction}（走位 → 开控制器 GUI → 读 errorID/powerSwitch → 必要时走到维护仓
 * 用工具箱/胶带右键一次 → 重开控制器确认）。维修工具不在身上且仓储有时，用
 * {@link TaskManager#startFetchFromStorage} 取 1 个。所有动作都受 TaskManager 的 stopAll 抢占约束。
 * 自动重建（BuildOrder pinnedSite）尚未接入，缺失只报告。</p>
 */
public final class MaintenanceService {
    private static final MaintenanceService INSTANCE = new MaintenanceService();

    /** 每 tick 最多检查多少个（轮转游标）目标，避免 200 个目标同一 tick 全扫。 */
    private static final int SHALLOW_BATCH_PER_TICK = 4;
    /** 有观测更新时，最多这么久落一次盘（lastCheckedAt / nextCheckAt 也要持久化）。 */
    private static final long SAVE_INTERVAL_MS = 30_000L;
    /** 快照重建间隔（设计：最多 1/s）。 */
    private static final long SNAPSHOT_INTERVAL_MS = 1_000L;

    public static final String ADOPT_ADDED = "ADDED";
    public static final String ADOPT_ALREADY_WATCHED = "ALREADY_WATCHED";
    public static final String ADOPT_CONFLICT = "CONFLICT";
    public static final String ADOPT_NOT_FOUND = "NOT_FOUND";
    public static final String ADOPT_LIMIT_REACHED = "LIMIT_REACHED";

    private final StationWatchStore store = StationWatchStore.get();
    private final MaintenancePolicy policy = MaintenancePolicy.defaults();
    private final List<StationWatch> watches = new ArrayList<>();
    private final Map<String, Long> lastControllerPollNano = new HashMap<>();
    private final Map<String, Long> lastDeepAt = new HashMap<>();
    private final Map<String, ControllerProbe> probes = new HashMap<>();
    private final Map<String, WatchEvaluation> evaluations = new HashMap<>();
    private final Map<String, MaintenanceObservation> observations = new HashMap<>();
    /** S5 P2：每个目标最近一次发起“从仓储取维修工具”的时间（避免空工具箱/取料失败反复取）。 */
    private final Map<String, Long> lastToolFetchAt = new HashMap<>();

    /** S5 P2：当前由 TaskManager 持有的维护动作（watch id / mode）；空串 = 没有。 */
    private String activeActionWatchId = "";
    private String activeActionKind = "";
    /** 取工具后给工具采样缓存一个刷新窗口，期间不再重复发起取料。 */
    private long toolFetchUntilMs;

    private boolean loaded;
    private String loadedWorldKey;
    private int loadedDim = Integer.MIN_VALUE;
    private boolean wasInWorld;
    private boolean dirty;
    private int cursor;
    private long lastObservedAtMs;
    private long lastSaveAtMs;
    private long lastSnapshotAtMs;
    private long toolsSampledAtMs;
    private MaintenanceInspector.ToolAvailability tools = MaintenanceInspector.ToolAvailability.unknown();
    private volatile MaintenanceSnapshot snapshot = MaintenanceSnapshot.empty();

    private String nextProbeId = "";
    private long nextProbeAt;
    private int alertCount;
    private long revision;

    private MaintenanceService() {
    }

    public static MaintenanceService get() {
        return INSTANCE;
    }

    public MaintenancePolicy policy() {
        return policy;
    }

    // =====================================================================
    //  Tick 生命周期
    // =====================================================================

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event == null || event.phase != TickEvent.Phase.START) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return;
        try {
            if (mc.theWorld == null) {
                unloadWorld();
                return;
            }
            if (mc.thePlayer == null) return;
            wasInWorld = true;
            tickInternal(mc);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[Maintenance] tick failed", t);
            try {
                saveIfDirty();
            } catch (Throwable ignored) {
            }
        }
    }

    private void tickInternal(Minecraft mc) {
        // 全局工单执行门控：关档 / 自动档未满足空闲时，维护工单（StationWatch 巡检 / 自动维修）暂停推进。
        if (!com.rtsforeman.legacy.workflow.WorkflowGate.get().allows(System.currentTimeMillis())) return;
        StorageAccessConfig.get().ensureLoadedCurrent();
        String worldKey = StationWatchStore.currentWorldKey(mc);
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        ensureWorldLoaded(worldKey, dim);
        long now = System.currentTimeMillis();

        if (toolsSampledAtMs == 0L || now - toolsSampledAtMs >= Math.max(1_000L, policy.shallowIntervalMs)) {
            tools = MaintenanceInspector.ToolAvailability.sample(mc);
            toolsSampledAtMs = now;
        }

        rotateShallow(mc, now);
        scheduleDeepProbe(mc, now);
        maybeDispatchMaintenanceAction(mc, now);

        if (snapshot == null || now - lastSnapshotAtMs >= SNAPSHOT_INTERVAL_MS) {
            rebuildSnapshot(now);
        }
        if (now - lastSaveAtMs >= SAVE_INTERVAL_MS && lastObservedAtMs > lastSaveAtMs) {
            dirty = true;
        }
        saveIfDirty();
    }

    private void ensureWorldLoaded(String worldKey, int dim) {
        if (loaded && loadedWorldKey != null && loadedWorldKey.equals(worldKey) && loadedDim == dim) return;
        if (dirty && loaded && loadedWorldKey != null) {
            store.save(loadedWorldKey, loadedDim, watches);
            dirty = false;
        }
        loaded = true;
        loadedWorldKey = worldKey;
        loadedDim = dim;
        watches.clear();
        observations.clear();
        evaluations.clear();
        lastControllerPollNano.clear();
        lastDeepAt.clear();
        probes.clear();
        lastToolFetchAt.clear();
        activeActionWatchId = "";
        activeActionKind = "";
        toolFetchUntilMs = 0L;
        cursor = 0;
        nextProbeId = "";
        nextProbeAt = 0L;
        lastObservedAtMs = 0L;
        lastSnapshotAtMs = 0L;
        toolsSampledAtMs = 0L;
        revision++;
        try {
            List<StationWatch> loadedList = store.load(worldKey, dim);
            if (loadedList != null) {
                for (StationWatch w : loadedList) {
                    if (w != null) watches.add(w);
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Maintenance] Failed to load watches for {} dim={}: {}", worldKey, dim, t.toString());
        }
        dirty = false;
        long now = System.currentTimeMillis();
        lastSaveAtMs = now;
        rebuildSnapshot(now);
        GtnhRtsMod.LOG.info("[Maintenance] Loaded {} watch(es) for {} dim={}", watches.size(), worldKey, dim);
    }

    private void unloadWorld() {
        if (!wasInWorld && !loaded) return;
        try {
            saveIfDirty();
        } catch (Throwable ignored) {
        }
        wasInWorld = false;
        loaded = false;
        loadedWorldKey = null;
        loadedDim = Integer.MIN_VALUE;
        watches.clear();
        observations.clear();
        evaluations.clear();
        lastControllerPollNano.clear();
        lastDeepAt.clear();
        probes.clear();
        lastToolFetchAt.clear();
        activeActionWatchId = "";
        activeActionKind = "";
        toolFetchUntilMs = 0L;
        cursor = 0;
        nextProbeId = "";
        nextProbeAt = 0L;
        dirty = false;
        revision++;
        snapshot = MaintenanceSnapshot.empty();
    }

    private void saveIfDirty() {
        if (!dirty || !loaded || loadedWorldKey == null) return;
        dirty = false;
        boolean ok = store.save(loadedWorldKey, loadedDim, watches);
        if (ok) {
            lastSaveAtMs = System.currentTimeMillis();
        } else {
            dirty = true;
            GtnhRtsMod.LOG.warn("[Maintenance] Could not persist watches for {} dim={}", loadedWorldKey, loadedDim);
        }
    }

    // =====================================================================
    //  浅层巡检（轮转分批）
    // =====================================================================

    private void rotateShallow(Minecraft mc, long now) {
        int total = watches.size();
        if (total == 0) return;
        int examined = Math.min(SHALLOW_BATCH_PER_TICK, total);
        for (int i = 0; i < examined; i++) {
            if (cursor >= total) cursor = 0;
            StationWatch w = watches.get(cursor);
            cursor = (cursor + 1) % total;
            if (w == null || !w.isDue(now)) continue;
            try {
                observeWatch(mc, w, now);
            } catch (Throwable t) {
                // 单个目标观测异常不能拖垮整个巡检；退避到 unknownRetryMs 再试。
                GtnhRtsMod.LOG.warn("[Maintenance] observe failed for {}: {}", w.controllerPos, t.toString());
                w.nextCheckAt = now + Math.max(1_000L, policy.unknownRetryMs);
                lastControllerPollNano.put(w.id, System.nanoTime());
            }
        }
    }

    private void observeWatch(Minecraft mc, StationWatch w, long now) {
        Long lastPoll = lastControllerPollNano.get(w.id);
        long since = lastPoll == null ? 0L : lastPoll;
        MaintenanceObservation obs = MaintenanceInspector.observeShallow(mc, w, now, since, tools);
        lastControllerPollNano.put(w.id, System.nanoTime());
        if (obs == null) return;

        ControllerProbe probe = probes.get(w.id);
        if (probe != null && Boolean.TRUE.equals(obs.multiblock)
                && obs.presence == MaintenanceObservation.Presence.PRESENT) {
            obs = MaintenanceInspector.withControllerProbe(obs, probe.errors, probe.powerSwitchOn,
                    probe.maintenanceConfirmed, probe.hatchPresent, probe.hatchPermitted);
        }

        WatchState beforeState = w.state;
        String beforeIssue = w.lastIssueCode;
        String beforeDetail = w.detail;
        WatchEvaluation ev = MaintenanceRules.observe(w, obs, policy);
        observations.put(w.id, obs);
        evaluations.put(w.id, ev);
        lastObservedAtMs = now;

        if (w.state != beforeState || !eq(w.lastIssueCode, beforeIssue) || !eq(w.detail, beforeDetail)) {
            dirty = true;
            revision++;
        }
        if (MaintenanceAlerts.shouldPublish(w, ev, now, policy)) {
            dirty = true;
            revision++;
            alertCount++;
            publishAlert(w, ev);
        }
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private void publishAlert(StationWatch w, WatchEvaluation ev) {
        String name = w.displayName == null || w.displayName.isEmpty() ? w.machineId : w.displayName;
        String title = RtsI18n.zhEn("维护提醒", "Maintenance alert");
        String value = name + " @" + w.controllerPos + "：" + ev.detail;
        String tone = ev.state == WatchState.MISSING || ev.state == WatchState.REPAIR_FAILED
                || ev.state == WatchState.CHANGED ? "err" : "warn";
        try {
            MuoniumIslandBridge.publishNotice(title, value, tone);
        } catch (Throwable ignored) {
        }
        GtnhRtsMod.LOG.info("[Maintenance] alert {} @{} state={} issue={} detail={}",
                name, w.controllerPos, ev.state, w.lastIssueCode, ev.detail);
    }

    // =====================================================================
    //  深层探测排程（只排程；执行动作属 S5.1）
    // =====================================================================

    /** 空闲门：无任务占用、无生产队列、无正在执行的建设订单、无打开的界面。 */
    public boolean isIdleForMaintenance(Minecraft mc) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return false;
        if (mc.currentScreen != null) return false;
        try {
            TaskManager tm = TaskManager.get();
            if (tm == null || tm.terminalBusy() || tm.isRunningQueue()) return false;
        } catch (Throwable t) {
            return false;
        }
        try {
            if (BuildOrderManager.get().isBusy()) return false;
        } catch (Throwable t) {
            return false;
        }
        return true;
    }

    private void scheduleDeepProbe(Minecraft mc, long now) {
        if (now < nextProbeAt) return;
        if (!isIdleForMaintenance(mc)) {
            nextProbeAt = now + 1_000L;
            return;
        }
        StationWatch best = null;
        long bestLast = Long.MAX_VALUE;
        for (StationWatch w : watches) {
            if (w == null || !w.enabled || w.state == WatchState.PAUSED) continue;
            if (!isProbeCandidate(w)) continue;
            Long at = lastDeepAt.get(w.id);
            long last = at == null ? 0L : at;
            if (last < bestLast) {
                bestLast = last;
                best = w;
            }
        }
        if (best == null) {
            nextProbeAt = now + Math.max(1_000L, policy.deepIntervalMs);
            nextProbeId = "";
            return;
        }
        nextProbeId = best.id == null ? "" : best.id;
        nextProbeAt = now + Math.max(1_000L, policy.deepIntervalMs);
        lastDeepAt.put(best.id, now);
        revision++;
        GtnhRtsMod.LOG.info("[Maintenance] deep probe scheduled for {} @{}", best.displayName, best.controllerPos);
    }

    private static boolean isProbeCandidate(StationWatch w) {
        return StationType.GT_MULTIBLOCK.name().equalsIgnoreCase(w.stationType);
    }

    /** 最近一次排程等待执行的深层探测目标 id（空串 = 无）。P2 会在空闲时把它交给 TaskManager 执行。 */
    public String getNextProbeId() {
        return nextProbeId == null ? "" : nextProbeId;
    }

    public long getNextProbeAt() {
        return nextProbeAt;
    }

    /**
     * S5.1 接点：显式控制器探测（走过控制器、开 GUI）读到 errorID 与 powerSwitch 后回调这里。
     * 读数会在该目标的下一次浅层评估里合并（{@link MaintenanceInspector#withControllerProbe}），
     * 成功后立即到期重评估。P1 自己不调用它。
     */
    public boolean recordControllerProbe(String watchId, int errors, Boolean powerSwitchOn, long now) {
        StationWatch w = findWatchById(watchId);
        if (w == null) return false;
        Boolean hatchPresent = false;
        Boolean hatchPermitted = false;
        Boolean maintenanceConfirmed = false;
        Minecraft mc = Minecraft.getMinecraft();
        World world = mc == null ? null : mc.theWorld;
        if (world != null && world.provider != null && world.provider.dimensionId == w.dimensionId
                && w.controllerPos != null) {
            try {
                TileEntity te = world.getTileEntity(w.controllerPos.x, w.controllerPos.y, w.controllerPos.z);
                WorldStation live = MaintenanceInspector.liveStation(world, te, w.controllerPos);
                BlockPos3 hatch = live == null ? null : live.getMaintenanceHatchPos();
                boolean present = false;
                boolean permitted = false;
                if (hatch != null) {
                    TileEntity hte = world.getTileEntity(hatch.x, hatch.y, hatch.z);
                    present = hte instanceof IGregTechTileEntity hgt
                            && hgt.getMetaTileEntity() instanceof MTEHatchMaintenance;
                    if (present) permitted = StorageAccessConfig.get().isMachinePartPermitted(hatch);
                }
                hatchPresent = present;
                hatchPermitted = present && permitted;
                maintenanceConfirmed = present && permitted
                        && GtMachineInspector.doesMultiblockNeedMaintenance(world, w.controllerPos, hatch);
            } catch (Throwable ignored) {
            }
        }
        ControllerProbe p = new ControllerProbe();
        p.errors = errors;
        p.powerSwitchOn = powerSwitchOn;
        p.maintenanceConfirmed = maintenanceConfirmed;
        p.hatchPresent = hatchPresent;
        p.hatchPermitted = hatchPermitted;
        probes.put(w.id, p);
        w.nextCheckAt = Math.min(w.nextCheckAt <= 0L ? now : w.nextCheckAt, now);
        dirty = true;
        revision++;
        return true;
    }

    private static final class ControllerProbe {
        int errors;
        Boolean powerSwitchOn;
        Boolean maintenanceConfirmed;
        Boolean hatchPresent;
        Boolean hatchPermitted;
    }

    // =====================================================================
    //  S5 P2：动作派发（深层探测 / 维修 / 取工具）——只在完全空闲时启动一个
    // =====================================================================

    /**
     * 每次 tick 在浅层巡检/深层排程之后调用。优先级：维修（已确诊 + 手上有工具）→ 取维修工具 →
     * 已排程的深层探测。所有动作经 {@link TaskManager#startMaintenanceAction} 串行持有；任何启动都要求
     * {@link #isIdleForMaintenance(Minecraft)} 为真，因此不需要抢占任何运行中的自动化。
     */
    private void maybeDispatchMaintenanceAction(Minecraft mc, long now) {
        if (!isIdleForMaintenance(mc)) return;
        TaskManager tm;
        try {
            tm = TaskManager.get();
        } catch (Throwable t) {
            return;
        }
        if (tm == null || tm.hasActiveMaintenanceAction()) return;

        // 1. 已确诊维护仓故障 + 手上有工具 → 维修
        StationWatch repair = null;
        long repairLast = Long.MAX_VALUE;
        for (StationWatch w : watches) {
            if (w == null) continue;
            MaintenanceObservation obs = observations.get(w.id);
            if (obs == null || !MaintenanceRules.canAutoRepair(w, obs, policy, now)) continue;
            if (w.lastAttemptAt < repairLast) {
                repairLast = w.lastAttemptAt;
                repair = w;
            }
        }
        if (repair != null) {
            if (startMaintenanceAction(tm, repair, MultiblockMaintenanceAction.Mode.REPAIR, now)) return;
            nextProbeAt = Math.max(nextProbeAt, now + 1_000L);
            return;
        }

        // 2. 已确诊需要工具但身上没有、仓储有 → 取 1 个（GT 工具箱 → IC2 工具箱 → 胶带）
        if (now >= toolFetchUntilMs) {
            for (StationWatch w : watches) {
                if (w == null) continue;
                MaintenanceObservation obs = observations.get(w.id);
                if (obs == null || !MaintenanceRules.needsToolFetch(w, obs, policy, now)) continue;
                Long lastFetch = lastToolFetchAt.get(w.id);
                if (lastFetch != null && now - lastFetch < 300_000L) continue;
                ItemKey key = MaintenanceTools.pickRepairFetchKey();
                if (key == null) continue;
                if (tm.startFetchFromStorage(key, 1)) {
                    lastToolFetchAt.put(w.id, now);
                    toolFetchUntilMs = now + 15_000L;
                    w.addHistory(new MaintenanceRecord(now, WatchIssue.REPAIR_TOOL_MISSING.name(),
                            "FETCH_TOOL", "STARTED", key.displayName), policy.historyLimit);
                    dirty = true;
                    revision++;
                    return;
                }
                return;
            }
        }

        // 3. 已排程的深层探测（nextProbeId 由 scheduleDeepProbe 填写）
        String pid = nextProbeId;
        if (pid == null || pid.isEmpty()) return;
        StationWatch probe = findWatchById(pid);
        if (probe == null || !probe.enabled || probe.state == WatchState.PAUSED || !isProbeCandidate(probe)) {
            nextProbeId = "";
            return;
        }
        if (startMaintenanceAction(tm, probe, MultiblockMaintenanceAction.Mode.PROBE, now)) {
            nextProbeId = "";
            return;
        }
        nextProbeAt = Math.max(nextProbeAt, now + 1_000L);
    }

    private boolean startMaintenanceAction(TaskManager tm, StationWatch w, MultiblockMaintenanceAction.Mode mode,
                                           long now) {
        if (tm == null || w == null || w.controllerPos == null) return false;
        MultiblockMaintenanceAction action = new MultiblockMaintenanceAction(w.id, w.controllerPos,
                w.displayName, mode);
        if (!tm.startMaintenanceAction(action)) return false;
        activeActionWatchId = w.id == null ? "" : w.id;
        activeActionKind = mode.name();
        if (mode == MultiblockMaintenanceAction.Mode.REPAIR) {
            MaintenanceRules.beginRepair(w, now, policy);
        }
        w.lastAttemptAt = now;
        dirty = true;
        revision++;
        GtnhRtsMod.LOG.info("[Maintenance] starting {} action for {} @{}", mode, w.displayName, w.controllerPos);
        return true;
    }

    /**
     * S5 P2：TaskManager 在维护动作 DONE/FAILED 后回调。成功与否以动作里重新打开控制器读到的
     * errorID 是否清零为准（{@link MultiblockMaintenanceAction#isRepairConfirmed()}）。
     */
    public void onMaintenanceActionFinished(MultiblockMaintenanceAction action, boolean failed, long now) {
        if (action == null) return;
        String id = action.getWatchId();
        if (!id.isEmpty() && id.equals(activeActionWatchId)) {
            activeActionWatchId = "";
            activeActionKind = "";
        }
        StationWatch w = findWatchById(id);
        if (w == null) return;
        String detail = action.getFailureReason();
        if (detail == null || detail.isEmpty()) detail = action.getStatusText();
        if (action.getMode() == MultiblockMaintenanceAction.Mode.REPAIR) {
            boolean success = !failed && action.isRepairConfirmed();
            if (success) {
                MaintenanceRules.finishRepair(w, true, detail, now, policy);
            } else {
                MaintenanceRules.finishRepair(w, false,
                        (detail == null || detail.isEmpty() ? "维修失败" : detail), now, policy);
            }
            w.addHistory(new MaintenanceRecord(now, WatchIssue.MAINTENANCE_REQUIRED.name(),
                    action.wasRepairClicked() ? "REPAIR_MAINTENANCE" : "REPAIR_PRECHECK",
                    success ? "OK" : "FAILED",
                    "errorID=" + (action.getErrors() < 0 ? "?" : "0x" + Integer.toHexString(action.getErrors()))
                            + " clicks=" + action.getRepairClicks()
                            + (detail == null || detail.isEmpty() ? "" : " " + detail)), policy.historyLimit);
            GtnhRtsMod.LOG.info("[Maintenance] repair {} for {}: {}", success ? "OK" : "FAILED",
                    w.displayName, detail);
        } else {
            w.addHistory(new MaintenanceRecord(now, w.lastIssueCode == null ? "" : w.lastIssueCode,
                    "PROBE", failed ? "FAILED" : "OK",
                    "errorID=" + (action.getErrors() < 0 ? "?" : "0x" + Integer.toHexString(action.getErrors()))
                            + " powerSwitch=" + action.getPowerSwitchOn()
                            + (failed && detail != null && !detail.isEmpty() ? " " + detail : "")),
                    policy.historyLimit);
            // 让下一次浅层评估尽快合并这次（或失败的）探测结果；未知不告警。
            if (w.nextCheckAt <= 0L || w.nextCheckAt > now) w.nextCheckAt = now;
            GtnhRtsMod.LOG.info("[Maintenance] probe {} for {}: errorID={} powerSwitch={} detail={}",
                    failed ? "FAILED" : "OK", w.displayName,
                    action.getErrors() < 0 ? "?" : "0x" + Integer.toHexString(action.getErrors()),
                    action.getPowerSwitchOn(), detail);
        }
        dirty = true;
        revision++;
    }

    /**
     * S5 P2：维护动作被其它自动化任务抢占 / stopAll 取消时由 TaskManager 回调。
     * 不记失败次数（不算维修失败），只把 REPAIRING 退回 NEED_MAINTENANCE 并写一条 PREEMPTED 历史，
     * 空闲后下一轮巡检可再次尝试。
     */
    public void onMaintenanceActionInterrupted(MultiblockMaintenanceAction action, long now) {
        if (action == null) return;
        String id = action.getWatchId();
        if (!id.isEmpty() && id.equals(activeActionWatchId)) {
            activeActionWatchId = "";
            activeActionKind = "";
        }
        StationWatch w = findWatchById(id);
        if (w == null) return;
        if (w.state == WatchState.REPAIRING) {
            w.state = WatchState.NEED_MAINTENANCE;
            w.stateSince = now;
            w.nextCheckAt = now;
        }
        w.addHistory(new MaintenanceRecord(now,
                w.lastIssueCode == null ? "" : w.lastIssueCode,
                action.getMode() == MultiblockMaintenanceAction.Mode.REPAIR ? "REPAIR_MAINTENANCE" : "PROBE",
                "PREEMPTED", "被其它自动化任务抢占/取消"), policy.historyLimit);
        dirty = true;
        revision++;
        GtnhRtsMod.LOG.info("[Maintenance] {} action for {} preempted", action.getMode(), w.displayName);
    }

    /** 当前由 TaskManager 持有的维护动作目标 id；空串 = 没有。 */
    public String getActiveActionWatchId() {
        return activeActionWatchId == null ? "" : activeActionWatchId;
    }

    /** 当前维护动作类型（PROBE / REPAIR）；空串 = 没有。 */
    public String getActiveActionKind() {
        return activeActionKind == null ? "" : activeActionKind;
    }

    // =====================================================================
    //  目标登记 / 变更（API / BuildOrder hook）
    // =====================================================================

    /** 尝试把某坐标的实时机器纳入监视的结果。 */
    public static final class AdoptResult {
        public final String status;
        public final StationWatch watch;
        public final String message;

        AdoptResult(String status, StationWatch watch, String message) {
            this.status = status;
            this.watch = watch;
            this.message = message == null ? "" : message;
        }

        public boolean added() {
            return ADOPT_ADDED.equals(status);
        }

        public boolean ok() {
            return ADOPT_ADDED.equals(status) || ADOPT_ALREADY_WATCHED.equals(status);
        }
    }

    private static AdoptResult result(String status, StationWatch watch, String message) {
        return new AdoptResult(status, watch, message);
    }

    /**
     * 玩家/API 按坐标纳入：实时读该坐标的站点身份（只认 GT 单方块/多方块与原版熔炉；读不到不改缓存当权威）。
     * 同坐标同身份幂等；同坐标不同身份不自动合并（CONFLICT）。
     */
    public AdoptResult adopt(Minecraft mc, BlockPos3 pos, WatchSource source, String displayName, String sourceRef) {
        if (mc == null || mc.theWorld == null || pos == null) return result(ADOPT_NOT_FOUND, null, "not in world");
        World world = mc.theWorld;
        try {
            if (pos.y < 0 || pos.y > 255 || !world.blockExists(pos.x, pos.y, pos.z)) {
                return result(ADOPT_NOT_FOUND, null, "chunk not loaded");
            }
        } catch (Throwable t) {
            return result(ADOPT_NOT_FOUND, null, "chunk not loaded");
        }
        TileEntity te;
        WorldStation live;
        try {
            te = world.getTileEntity(pos.x, pos.y, pos.z);
            live = MaintenanceInspector.liveStation(world, te, pos);
        } catch (Throwable t) {
            live = null;
        }
        if (live == null) return result(ADOPT_NOT_FOUND, null, "no recognizable machine at " + pos);

        String worldKey = StationWatchStore.currentWorldKey(mc);
        int dim = world.provider != null ? world.provider.dimensionId : 0;
        ensureWorldLoaded(worldKey, dim);
        StationWatch existing = findWatchAt(pos);
        if (existing != null) {
            if (sameIdentity(existing, live)) {
                return result(ADOPT_ALREADY_WATCHED, existing, "already watched");
            }
            return result(ADOPT_CONFLICT, existing, "a different machine identity is already watched at " + pos);
        }
        if (watches.size() >= StationWatchStore.MAX_WATCHES_PER_FILE) {
            return result(ADOPT_LIMIT_REACHED, null, "watch limit reached ("
                    + StationWatchStore.MAX_WATCHES_PER_FILE + ")");
        }
        String name = displayName == null || displayName.trim().isEmpty() ? live.displayName : displayName.trim();
        StationWatch w = StationWatch.create(worldKey, dim, pos, live.type.name(), live.machineId, name,
                source == null ? WatchSource.MANUAL : source, sourceRef == null ? "" : sourceRef,
                System.currentTimeMillis());
        w.metaTileId = live.metaTileId;
        w.tier = live.tier;
        watches.add(w);
        dirty = true;
        revision++;
        saveIfDirty();
        GtnhRtsMod.LOG.info("[Maintenance] watch added {} @{} type={} machine={}", name, pos, live.type, live.machineId);
        return result(ADOPT_ADDED, w, "added");
    }

    /**
     * BuildOrderManager 的“建成即登记”hook：每个 site 验证成功时调用（批量订单每台都会调）。
     * 幂等（同坐标同身份返回已有 watch）；不重新读世界，直接用订单验证时的站点快照。
     */
    public StationWatch onSiteBuilt(BuildOrder order, BuildOrder.Site site, BuildDevice device, WorldStation station) {
        if (order == null || site == null || site.pos == null || station == null) return null;
        try {
            String worldKey = order.worldId == null ? "" : order.worldId;
            ensureWorldLoaded(worldKey, order.dim);
            StationWatch existing = findWatchAt(site.pos);
            if (existing != null) {
                if (sameIdentity(existing, station)) return existing;
                GtnhRtsMod.LOG.warn("[Maintenance] identity conflict at {} for order {}; existing watch kept",
                        site.pos, order.id);
                return existing;
            }
            if (watches.size() >= StationWatchStore.MAX_WATCHES_PER_FILE) {
                GtnhRtsMod.LOG.warn("[Maintenance] watch limit reached; not adding {}", site.pos);
                return null;
            }
            String name = device != null && device.displayName != null && !device.displayName.isEmpty()
                    ? device.displayName : station.displayName;
            StationWatch w = StationWatch.create(worldKey, order.dim, site.pos, station.type.name(),
                    station.machineId, name, WatchSource.BUILT_BY_ORDER, order.id, System.currentTimeMillis());
            w.metaTileId = station.metaTileId;
            w.tier = station.tier;
            watches.add(w);
            dirty = true;
            revision++;
            GtnhRtsMod.LOG.info("[Maintenance] adopted built site {} @{} from order {}", name, site.pos, order.id);
            return w;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[Maintenance] onSiteBuilt failed: {}", t.toString());
            return null;
        }
    }

    private static boolean sameIdentity(StationWatch w, WorldStation live) {
        if (w == null || live == null) return false;
        if (!w.stationType.isEmpty() && !w.stationType.equalsIgnoreCase(live.type.name())) return false;
        if (!w.machineId.isEmpty() && !w.machineId.equalsIgnoreCase(live.machineId)) return false;
        if (w.metaTileId >= 0 && w.metaTileId != live.metaTileId) return false;
        if (w.tier >= 0 && w.tier != live.tier) return false;
        return true;
    }

    public boolean removeWatch(String id) {
        StationWatch w = findWatchById(id);
        if (w == null) return false;
        watches.remove(w);
        observations.remove(w.id);
        evaluations.remove(w.id);
        lastControllerPollNano.remove(w.id);
        lastDeepAt.remove(w.id);
        probes.remove(w.id);
        if (w.id != null && w.id.equals(nextProbeId)) nextProbeId = "";
        dirty = true;
        revision++;
        saveIfDirty();
        return true;
    }

    public boolean pauseWatch(String id) {
        StationWatch w = findWatchById(id);
        if (w == null) return false;
        w.pause();
        dirty = true;
        revision++;
        saveIfDirty();
        return true;
    }

    public boolean resumeWatch(String id) {
        StationWatch w = findWatchById(id);
        if (w == null) return false;
        w.resume(System.currentTimeMillis());
        dirty = true;
        revision++;
        saveIfDirty();
        return true;
    }

    // =====================================================================
    //  只读访问器
    // =====================================================================

    public List<StationWatch> getWatches() {
        return Collections.unmodifiableList(new ArrayList<>(watches));
    }

    public StationWatch findWatchById(String id) {
        if (id == null) return null;
        for (StationWatch w : watches) {
            if (w != null && id.equals(w.id)) return w;
        }
        return null;
    }

    public StationWatch findWatchAt(BlockPos3 pos) {
        if (pos == null) return null;
        for (StationWatch w : watches) {
            if (w != null && pos.equals(w.controllerPos)) return w;
        }
        return null;
    }

    /** 最近一次浅层巡检的观测（只读；可能为 null）。 */
    public MaintenanceObservation getLastObservation(String id) {
        return id == null ? null : observations.get(id);
    }

    /** 当前世界+维度的最新快照（遥测/API 用，不含可变引用）。 */
    public MaintenanceSnapshot snapshot() {
        return snapshot;
    }

    private void rebuildSnapshot(long now) {
        lastSnapshotAtMs = now;
        snapshot = MaintenanceSnapshot.of(loadedWorldKey == null ? "" : loadedWorldKey, loadedDim, watches,
                evaluations, now);
    }

    public String getLoadedWorldKey() {
        return loadedWorldKey;
    }

    public int getLoadedDim() {
        return loadedDim;
    }

    public int getAlertCount() {
        return alertCount;
    }

    public long revision() {
        return revision;
    }
}
