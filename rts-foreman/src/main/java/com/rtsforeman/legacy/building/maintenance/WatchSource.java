package com.rtsforeman.legacy.building.maintenance;

import java.util.Locale;

/** 维护目标从哪来：本 mod 建成 / 供电工单 / 用户手动纳入。 */
public enum WatchSource {
    BUILT_BY_ORDER,
    POWER_TICKET,
    MANUAL;

    public static WatchSource parse(String raw, WatchSource fallback) {
        if (raw == null) return fallback;
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }
}
