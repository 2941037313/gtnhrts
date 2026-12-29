package com.rtsforeman.legacy.compat.nei;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.Tags;
import codechicken.nei.api.IConfigureNEI;

/**
 * 由 GTNH 2.9.0 NotEnoughItems 自动扫描发现的配置入口（类名匹配 NEI*Config 规范）。
 */
public final class NEIGtnhRtsConfig implements IConfigureNEI {
    @Override
    public void loadConfig() {
        NeiBridge.init();
    }

    @Override
    public String getName() {
        return GtnhRtsMod.NAME;
    }

    @Override
    public String getVersion() {
        return Tags.VERSION;
    }
}
