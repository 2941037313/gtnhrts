package com.rtsforeman.legacy.compat;

import java.lang.reflect.Method;

/** 1.7.10 的 FurnaceRecipes 只记录输入和产出。CutCorners 在熔炉 tick 中调用这个策略。 */
public final class CutCornersFurnaceTiming {
    public static final int VANILLA_TICKS = 200;
    private static final Method GET_STRATEGY;
    private static final Method GET_SMELTING_TIME;

    static {
        Method strategy = null;
        Method smelting = null;
        try {
            Class<?> mod = Class.forName("cn.elytra.gtnh.cutcorners.CutCorners", false,
                    CutCornersFurnaceTiming.class.getClassLoader());
            strategy = mod.getMethod("getStrategy");
            smelting = strategy.getReturnType().getMethod("getMaxFurnaceSmeltingTime", int.class);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // 未安装 CutCorners 或该版本没有熔炉策略接口。
        }
        GET_STRATEGY = strategy;
        GET_SMELTING_TIME = smelting;
    }

    private CutCornersFurnaceTiming() {}

    public static int currentTicks() {
        if (GET_SMELTING_TIME != null) {
            try {
                Object strategy = GET_STRATEGY.invoke(null);
                if (strategy != null) {
                    return Math.max(1, (Integer) GET_SMELTING_TIME.invoke(strategy, VANILLA_TICKS));
                }
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // 可选模组尚未就绪时使用原版值。
            }
        }
        return VANILLA_TICKS;
    }
}
