package com.gtnhrts.nei;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.Tags;
import codechicken.nei.api.IConfigureNEI;

/**
 * Auto-discovered by GTNH 2.9.0 NotEnoughItems (class name matches NEI*Config).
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
