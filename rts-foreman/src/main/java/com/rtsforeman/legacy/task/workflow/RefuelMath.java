package com.rtsforeman.legacy.task.workflow;

/** 补料模板的纯数值规则：阈值、满量都从工单配置传入，不在这里写死。 */
public final class RefuelMath {
    private RefuelMath() {}

    /** 缺口 = 配置的补满量 − 当前数量；负数 / 超过满量都夹回 0..fillTo。 */
    public static int gap(int count, int fillTo) {
        int cap = Math.max(0, fillTo);
        return cap - Math.max(0, Math.min(cap, count));
    }

    /** 只有缺口严格大于配置的阈值才需要补。 */
    public static boolean shouldRefuel(int gap, int triggerGap) {
        return gap > triggerGap;
    }

    /** 水位守卫：配置了 minWaterMb（>0）时，水量必须 ≥ 它才允许触发；0 表示不设水位门槛。 */
    public static boolean waterAllows(int waterAmount, int minWaterMb) {
        return minWaterMb <= 0 || waterAmount >= minWaterMb;
    }
}
