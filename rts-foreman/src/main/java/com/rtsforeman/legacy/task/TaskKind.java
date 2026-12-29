package com.rtsforeman.legacy.task;

import java.util.Locale;

/**
 * 工单核心的任务种类（docs/workorder-core-v1.md §1.2）。
 *
 * <p>第一阶段只启用生产 / 建造相关的 kind：{@link #CRAFT}、{@link #BUILD}、{@link #FLATTEN}、
 * {@link #ROOF}、{@link #POWER}、{@link #MAINTAIN}。采集 / 种植 / 补料只是规划，暂不实现。</p>
 */
public enum TaskKind {
    // 生产
    CRAFT,
    // 建造
    BUILD, FLATTEN, ROOF, POWER, MAINTAIN,
    // 规划中（第一阶段不实现）
    GATHER, PLANT, HARVEST, REFUEL, RESTOCK;

    public boolean isPhase1() {
        return this == CRAFT || this == BUILD || this == FLATTEN || this == ROOF
                || this == POWER || this == MAINTAIN;
    }

    /** 宽松解析；不认识的返回 null（不抛异常）。 */
    public static TaskKind parse(String raw) {
        if (raw == null) return null;
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
