package com.rtsforeman.legacy.building.maintenance;

/**
 * 一次巡检采样能得出的问题码（纯枚举）。{@link #OK} 只在“已确认健康”时出现，
 * 未知 / 未探测的观测不会得到 {@code OK}。
 *
 * <p>Severity 表示“这条问题通常该怎么处理”，不在此处做任何动作：</p>
 * <ul>
 *   <li>{@link Severity#AUTO}：有明确自动修复路径（维修仓 / 软锤），但必须由决策层再确认。</li>
 *   <li>{@link Severity#ATTENTION}：只报告，需要人看。</li>
 *   <li>{@link Severity#MISSING}：方块已经不在。</li>
 *   <li>{@link Severity#INFO}：不是问题（正常 / 未加载）。</li>
 * </ul>
 */
public enum WatchIssue {
    OK(Severity.INFO, "设备正常"),
    CHUNK_UNLOADED(Severity.INFO, "区块未加载，暂不判定"),

    BLOCK_GONE(Severity.MISSING, "控制器方块已缺失"),
    BLOCK_REPLACED(Severity.ATTENTION, "原位方块身份不符"),
    STRUCTURE_BROKEN(Severity.ATTENTION, "多方块结构损坏"),
    MAINTENANCE_REQUIRED(Severity.AUTO, "需要维护（维护仓可修）"),
    MAINTENANCE_HATCH_MISSING(Severity.ATTENTION, "需要维护但维护仓不可用"),
    REPAIR_TOOL_MISSING(Severity.ATTENTION, "缺少可用的维护工具箱或胶带"),
    WORK_DISABLED(Severity.AUTO, "控制器已关机（需要软锤）"),
    OUTPUT_BLOCKED(Severity.ATTENTION, "输出堵塞或无法推进"),
    UNDERPOWERED(Severity.ATTENTION, "供电不足"),
    POWER_SUSPECTED(Severity.ATTENTION, "疑似供电不足"),
    CONTROLLER_ERROR_OTHER(Severity.ATTENTION, "其它控制器错误"),
    STATION_NOT_PERMITTED(Severity.ATTENTION, "站点未登记或无权限"),
    DEVICE_UNSUPPORTED(Severity.ATTENTION, "设备类型不受支持");

    public enum Severity {
        AUTO,
        ATTENTION,
        MISSING,
        INFO
    }

    private final Severity severity;
    private final String label;

    WatchIssue(Severity severity, String label) {
        this.severity = severity;
        this.label = label;
    }

    public Severity severity() {
        return severity;
    }

    public String label() {
        return label;
    }
}
