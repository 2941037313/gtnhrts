package com.rtsforeman.legacy.building.placement;

/**
 * 「可达最近」路径规划的运行时开关（默认 true）。
 *
 * <p>用户 2026-12-23：要能随时切换对比（false = 旧的欧氏距离/规划顺序；true = 真实步行代价的最近可达），
 * 不用热加载。真值持久化在 {@code StorageAccessConfig}（properties {@code placement.reach} + storage_kv）；
 * 这里做内存缓存，第一次读时从配置初始化。</p>
 */
public final class PlacementNavConfig {
    private static volatile boolean loaded;
    private static volatile boolean reachEnabled = true;

    private PlacementNavConfig() {}

    public static boolean isReachEnabled() {
        if (!loaded) {
            loaded = true;
            try {
                reachEnabled = com.rtsforeman.legacy.world.StorageAccessConfig.get().isReachPlacementEnabled();
            } catch (Throwable ignored) {
            }
        }
        return reachEnabled;
    }

    public static void setReachEnabled(boolean on) {
        reachEnabled = on;
        loaded = true;
        try {
            com.rtsforeman.legacy.world.StorageAccessConfig.get().setReachPlacementEnabled(on);
        } catch (Throwable ignored) {
        }
    }
}
