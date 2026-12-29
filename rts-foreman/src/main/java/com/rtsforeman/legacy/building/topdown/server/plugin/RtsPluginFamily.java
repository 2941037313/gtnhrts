package com.rtsforeman.legacy.building.topdown.server.plugin;

/**
 * 描述已安装 RTS 插件的互斥唯一性分组。
 *
 * <p>这是服务端校验规则而非 UI 槽位分类。玩家无需看到这些家族名称；
 * 插件服务会在修改任何背包数据前使用它们拒绝重复或互斥的插件安装请求。
 */
public enum RtsPluginFamily {
    UNIQUE(false),
    RANGE_EXTENSION(true),
    HARVEST_TIER(true);

    private final boolean mutuallyExclusive;

    RtsPluginFamily(boolean mutuallyExclusive) {
        this.mutuallyExclusive = mutuallyExclusive;
    }

    public boolean mutuallyExclusive() {
        return this.mutuallyExclusive;
    }
}
