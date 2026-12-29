package com.rtsforeman.legacy.building.maintenance;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 一个被监视的站点（S5 简版持久化行）：身份 + 可变健康状态 + 尝试/冷却 + 有限历史。
 *
 * <p>它是自持的维护清单，不是 {@code StationRegistry} 的发现缓存：缓存会过期、会按实时权限过滤，
 * 而这里的每个目标由 UUID 标识，持久化在 {@code config/gtnhrts/maintenance/<worldKey>_d<dim>.json}。
 * 发现逻辑不写入这里；只有“建成 / 纳入 / 供电工单”才登记目标。</p>
 */
public final class StationWatch {
    /** 每目标持久化历史条数上限。 */
    public static final int HISTORY_LIMIT = 32;

    // ---- 身份（登记后基本不变；由 StationWatchStore 持久化） ----
    public String id;
    public String worldKey = "";
    public int dimensionId;
    public BlockPos3 controllerPos;
    /** 期望的 StationType.name()（GT_MULTIBLOCK / GT_SINGLEBLOCK / VANILLA_FURNACE / ...）。 */
    public String stationType = "";
    public String machineId = "";
    public String displayName = "";
    /** 期望的 GT metaTileId；未知为 -1。 */
    public int metaTileId = -1;
    /** 期望的 tier；未知为 -1。 */
    public int tier = -1;
    public WatchSource source = WatchSource.MANUAL;
    /** 来源引用（订单 id / 供电工单 id / 空串）。 */
    public String sourceRef = "";

    // ---- 偏好 ----
    public boolean enabled = true;
    public boolean autoMaintenance = true;
    public boolean autoRebuild = false;

    // ---- 调度 / 健康（可变） ----
    public long createdAt;
    public long lastCheckedAt;
    public long nextCheckAt;
    public long stateSince;
    public WatchState state = WatchState.UNKNOWN;
    /** 最近一次“已确认”（非 UNKNOWN）的健康态；未知期间保留旧值。 */
    public WatchState lastHealth = WatchState.UNKNOWN;
    public String lastIssueCode = "";
    public String detail = "";
    public int consecutiveFailures;
    public long cooldownUntil;
    public boolean abandoned;
    public long lastAttemptAt;
    public int repairAttempts;
    public long lastAlertAt;
    public String lastAlertedCode = "";
    public final List<MaintenanceRecord> history = new ArrayList<>();

    public StationWatch() {
    }

    public StationWatch(String id, String worldKey, int dimensionId, BlockPos3 controllerPos,
                        String stationType, String machineId, String displayName,
                        WatchSource source, String sourceRef) {
        this.id = id;
        this.worldKey = worldKey == null ? "" : worldKey;
        this.dimensionId = dimensionId;
        this.controllerPos = controllerPos;
        this.stationType = stationType == null ? "" : stationType;
        this.machineId = machineId == null ? "" : machineId;
        this.displayName = displayName == null ? "" : displayName;
        this.source = source == null ? WatchSource.MANUAL : source;
        this.sourceRef = sourceRef == null ? "" : sourceRef;
    }

    /** 生成一个带新 UUID 的目标；{@code nextCheckAt = now} 表示立刻到期。 */
    public static StationWatch create(String worldKey, int dimensionId, BlockPos3 controllerPos,
                                      String stationType, String machineId, String displayName,
                                      WatchSource source, String sourceRef, long now) {
        StationWatch watch = new StationWatch(UUID.randomUUID().toString(), worldKey, dimensionId,
                controllerPos, stationType, machineId, displayName, source, sourceRef);
        watch.createdAt = now;
        watch.stateSince = now;
        watch.nextCheckAt = now;
        return watch;
    }

    /** 用户关闭监视：立即 PAUSED，不再到期。 */
    public void pause() {
        this.enabled = false;
        this.state = WatchState.PAUSED;
    }

    /**
     * 用户重新打开监视：清到 UNKNOWN（下一次观测再判定，绝不直接恢复 HEALTHY）。
     * 不清失败计数 / abandoned —— 需要用户显式重置才会重新尝试自动处理。
     */
    public void resume(long now) {
        this.enabled = true;
        if (this.state == WatchState.PAUSED) {
            this.state = WatchState.UNKNOWN;
            this.stateSince = now;
        }
        this.nextCheckAt = now;
    }

    /** 清空自动处理的退避状态（用户手动重试 / 重新纳入时调用）。 */
    public void resetAttempts(long now) {
        this.consecutiveFailures = 0;
        this.repairAttempts = 0;
        this.cooldownUntil = 0L;
        this.abandoned = false;
        this.nextCheckAt = now;
        if (this.state == WatchState.REPAIR_FAILED) {
            this.state = WatchState.UNKNOWN;
            this.stateSince = now;
        }
    }

    /** 目标是否到期应检查：暂停 / 关闭的不检查。 */
    public boolean isDue(long now) {
        return enabled && state != WatchState.PAUSED && now >= nextCheckAt;
    }

    /** 追加一条历史并裁剪到 limit 条（保留最新）。 */
    public void addHistory(MaintenanceRecord record, int limit) {
        if (record == null) return;
        history.add(record);
        int cap = limit > 0 ? limit : HISTORY_LIMIT;
        while (history.size() > cap) history.remove(0);
    }

    public MaintenanceRecord lastRecord() {
        return history.isEmpty() ? null : history.get(history.size() - 1);
    }
}
