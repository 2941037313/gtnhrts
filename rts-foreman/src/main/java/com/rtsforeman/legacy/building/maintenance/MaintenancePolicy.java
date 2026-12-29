package com.rtsforeman.legacy.building.maintenance;

/**
 * 维护巡检的纯配置（默认值即 s4-power-design S5 简版与 s5-maintenance-design 的口径）。
 * 可由全局配置 / 每目标偏好覆盖；本类不做 IO，也不含 MC 类型。
 */
public final class MaintenancePolicy {
    /** 浅层巡检基础间隔（约 5s）。 */
    public long shallowIntervalMs = 5_000L;
    /** 多方块深层探测轮转间隔（约 30s）。 */
    public long deepIntervalMs = 30_000L;
    /** 观测不可信（未加载 / 未同步）时的复查间隔；未知不告警，也不重试动作。 */
    public long unknownRetryMs = 30_000L;
    /** 失败退避起点：60s * 2^(failures-1)。 */
    public long failureCooldownBaseMs = 60_000L;
    /** 失败退避上限 30min。 */
    public long failureCooldownMaxMs = 1_800_000L;
    /** 修复成功后的观察冷却（约 60s）。 */
    public long repairSuccessCooldownMs = 60_000L;
    /** 连续失败达到该次数后放弃自动处理（abandoned）。 */
    public int maxConsecutiveFailures = 3;
    /** 同类告警的最短重发间隔（约 5min）。 */
    public long alertCooldownMs = 300_000L;
    /** 是否允许自动维修（维修仓 / 取工具 / 软锤）。默认开；动作执行层还需自己检查。 */
    public boolean autoRepair = true;
    /** 是否允许原址重建。默认关。 */
    public boolean autoRebuild = false;
    /** 每目标历史记录上限。 */
    public int historyLimit = StationWatch.HISTORY_LIMIT;

    public static MaintenancePolicy defaults() {
        return new MaintenancePolicy();
    }

    /**
     * 第 failures 次连续失败后的冷却时长（failures 从 1 开始）：base, 2*base, 4*base, ... 封顶 max。
     * 0 / 负数返回 0。算术溢出按上限处理。
     */
    public long cooldownFor(int failures) {
        if (failures <= 0) return 0L;
        long base = Math.max(0L, failureCooldownBaseMs);
        long max = Math.max(base, failureCooldownMaxMs);
        int shift = Math.min(30, failures - 1);
        long value;
        if (base != 0 && base > (Long.MAX_VALUE >> shift)) value = max;
        else value = base * (1L << shift);
        if (value < 0 || value > max) value = max;
        return Math.min(max, value);
    }

    /** 已确认健康时下一次检查时间。 */
    public long nextCheckAfterHealthy(long now) {
        return now + Math.max(0L, shallowIntervalMs);
    }

    /** 观测未知时下一次检查时间（不提前、不重试动作）。 */
    public long nextCheckAfterUnknown(long now) {
        return now + Math.max(0L, unknownRetryMs);
    }

    /** 已确认问题 / 冷却期时下一次检查时间：不超过（now + shallow）也不早于 cooldownUntil。 */
    public long nextCheckAfterProblem(long now, long cooldownUntil) {
        long earliest = now + Math.max(0L, shallowIntervalMs);
        return Math.max(earliest, cooldownUntil);
    }
}
