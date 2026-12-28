package com.gtnhrts.forge.compat.nei;

import com.gtnhrts.rts.ui.compat.nei.NeiBridge;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;

/**
 * Forge-only NEI probe. It reads the mod list without loading any NEI class, so an installation
 * without NEI can never fail with NoClassDefFoundError here.
 */
public final class ForgeNeiProbe implements NeiBridge.Probe {
    public static final String MOD_ID = "NotEnoughItems";

    @Override
    public NeiBridge.Detection probe() {
        try {
            if (!Loader.isModLoaded(MOD_ID)) {
                return NeiBridge.Detection.absent();
            }
            ModContainer container = Loader.instance().getIndexedModList().get(MOD_ID);
            if (container == null) {
                return NeiBridge.Detection.failed("mod-container-missing");
            }
            String version = container.getVersion();
            NeiBridge.Detection classified = NeiBridge.classifyVersion(version);
            if (classified.state() == NeiBridge.State.AVAILABLE) {
                return classified;
            }
            if (classified.state() == NeiBridge.State.INCOMPATIBLE) {
                return NeiBridge.Detection.incompatible(version == null ? "" : version, classified.detailCode());
            }
            return NeiBridge.Detection.failed("version-probe-failed");
        } catch (RuntimeException | LinkageError failure) {
            return NeiBridge.Detection.failed("probe-failed:" + failure.getClass().getSimpleName());
        }
    }
}
