package com.rtsforeman.legacy.building.maintenance;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * S5 P1：维护巡检验收结果的不可变快照（遥测 / 外部 API / UI 只读它，不直接读世界）。
 * 由 {@link MaintenanceService} 周期重建（最多每秒一次）。
 */
public final class MaintenanceSnapshot {
    public final String worldKey;
    public final int dimensionId;
    public final long sampledAt;
    public final int total;
    public final int enabled;
    public final int healthy;
    public final int problem;
    public final int unknown;
    /** 每个 {@link WatchState} 的数量（含 0；枚举全量）。 */
    public final Map<WatchState, Integer> byState;
    public final List<Entry> entries;

    private MaintenanceSnapshot(String worldKey, int dimensionId, long sampledAt, int total, int enabled,
                                int healthy, int problem, int unknown, Map<WatchState, Integer> byState,
                                List<Entry> entries) {
        this.worldKey = worldKey == null ? "" : worldKey;
        this.dimensionId = dimensionId;
        this.sampledAt = sampledAt;
        this.total = total;
        this.enabled = enabled;
        this.healthy = healthy;
        this.problem = problem;
        this.unknown = unknown;
        this.byState = Collections.unmodifiableMap(byState);
        this.entries = Collections.unmodifiableList(entries);
    }

    public static MaintenanceSnapshot empty() {
        return of("", 0, Collections.<StationWatch>emptyList(), null, 0L);
    }

    /** 纯函数：从当前 watch 列表 + 最近一次规则结论文本重建快照。 */
    public static MaintenanceSnapshot of(String worldKey, int dimensionId, List<StationWatch> watches,
                                         Map<String, WatchEvaluation> evaluations, long now) {
        EnumMap<WatchState, Integer> counts = new EnumMap<>(WatchState.class);
        for (WatchState s : WatchState.values()) counts.put(s, 0);
        List<Entry> entries = new ArrayList<>();
        int enabled = 0, healthy = 0, problem = 0, unknown = 0;
        if (watches != null) {
            for (StationWatch w : watches) {
                if (w == null) continue;
                WatchState state = w.state == null ? WatchState.UNKNOWN : w.state;
                counts.put(state, counts.get(state) + 1);
                if (w.enabled) enabled++;
                if (state == WatchState.HEALTHY) healthy++;
                else if (state == WatchState.UNKNOWN) unknown++;
                else if (state.isProblem()) problem++;
                WatchEvaluation ev = evaluations == null ? null : evaluations.get(w.id);
                List<String> codes = ev == null ? Collections.<String>emptyList() : ev.issueCodes();
                String detail = ev != null ? ev.detail : w.detail;
                entries.add(new Entry(w, state, codes, detail));
            }
        }
        return new MaintenanceSnapshot(worldKey, dimensionId, now, entries.size(), enabled, healthy, problem,
                unknown, counts, entries);
    }

    public int count(WatchState state) {
        Integer n = state == null ? null : byState.get(state);
        return n == null ? 0 : n;
    }

    /** 一条目标的只读副本（不持有可变 StationWatch 引用）。 */
    public static final class Entry {
        public final String id;
        public final String displayName;
        public final String stationType;
        public final String machineId;
        public final BlockPos3 pos;
        public final int tier;
        public final int metaTileId;
        public final String source;
        public final String sourceRef;
        public final WatchState state;
        public final WatchState lastHealth;
        public final String lastIssueCode;
        public final String detail;
        public final boolean enabled;
        public final boolean autoMaintenance;
        public final boolean autoRebuild;
        public final boolean abandoned;
        public final int consecutiveFailures;
        public final int repairAttempts;
        public final long createdAt;
        public final long lastCheckedAt;
        public final long nextCheckAt;
        public final long cooldownUntil;
        public final long lastAlertAt;
        public final long lastAttemptAt;
        public final List<String> issueCodes;

        Entry(StationWatch w, WatchState state, List<String> issueCodes, String detail) {
            this.id = w.id;
            this.displayName = w.displayName == null ? "" : w.displayName;
            this.stationType = w.stationType == null ? "" : w.stationType;
            this.machineId = w.machineId == null ? "" : w.machineId;
            this.pos = w.controllerPos;
            this.tier = w.tier;
            this.metaTileId = w.metaTileId;
            this.source = w.source == null ? "" : w.source.name();
            this.sourceRef = w.sourceRef == null ? "" : w.sourceRef;
            this.state = state;
            this.lastHealth = w.lastHealth == null ? WatchState.UNKNOWN : w.lastHealth;
            this.lastIssueCode = w.lastIssueCode == null ? "" : w.lastIssueCode;
            this.detail = detail == null ? "" : detail;
            this.enabled = w.enabled;
            this.autoMaintenance = w.autoMaintenance;
            this.autoRebuild = w.autoRebuild;
            this.abandoned = w.abandoned;
            this.consecutiveFailures = w.consecutiveFailures;
            this.repairAttempts = w.repairAttempts;
            this.createdAt = w.createdAt;
            this.lastCheckedAt = w.lastCheckedAt;
            this.nextCheckAt = w.nextCheckAt;
            this.cooldownUntil = w.cooldownUntil;
            this.lastAlertAt = w.lastAlertAt;
            this.lastAttemptAt = w.lastAttemptAt;
            this.issueCodes = Collections.unmodifiableList(new ArrayList<>(issueCodes));
        }
    }
}
