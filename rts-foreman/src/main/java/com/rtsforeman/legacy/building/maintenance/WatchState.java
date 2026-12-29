package com.rtsforeman.legacy.building.maintenance;

import java.util.Locale;

/**
 * S5 维护监视目标的聚合健康态（纯枚举，不含任何 Minecraft 类型）。
 *
 * <p>语义约定：{@link #UNKNOWN} 永远不等于 {@link #HEALTHY}；未加载 / 未同步 / 读数过期一律
 * 落回 {@link #UNKNOWN}。{@link #PAUSED} 表示用户关闭了该目标的监视；{@link #REPAIRING} 是
 * 动作进行中的瞬时态，由 {@link MaintenanceRules#beginRepair} / {@link MaintenanceRules#finishRepair}
 * 维护。</p>
 */
public enum WatchState {
    UNKNOWN("未知"),
    HEALTHY("正常"),
    NEED_MAINTENANCE("需维护"),
    UNPOWERED("供电不足"),
    DISABLED("已关机"),
    BLOCKED("受阻"),
    MISSING("缺失"),
    CHANGED("已变更"),
    REPAIRING("修复中"),
    REPAIR_FAILED("修复失败"),
    PAUSED("已暂停");

    private final String label;

    WatchState(String label) {
        this.label = label;
    }

    /** 给 UI / detail 用的中文短标签。 */
    public String label() {
        return label;
    }

    public boolean isHealthy() {
        return this == HEALTHY;
    }

    public boolean isUnknown() {
        return this == UNKNOWN;
    }

    /** 已确认的问题（不是未知、健康、暂停或动作进行中）。 */
    public boolean isProblem() {
        return this != UNKNOWN && this != HEALTHY && this != PAUSED && this != REPAIRING;
    }

    /** 容错解析：未知/损坏的字符串回落到 fallback（默认绝不能是 HEALTHY）。 */
    public static WatchState parse(String raw, WatchState fallback) {
        if (raw == null) return fallback;
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    public static WatchState parse(String raw) {
        return parse(raw, UNKNOWN);
    }
}
