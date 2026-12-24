package com.gtnhrts.forge.discover;

import com.gtnhrts.rts.core.module.registry.OptionalModProbe;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;

/** Queries FML's loaded container list without version-range interpretation or throwing. */
public final class ForgeOptionalModProbe implements OptionalModProbe {

    @Override
    public ProbeResult probe(String modId) {
        if (modId == null || modId.isEmpty()) {
            return ProbeResult.absent(null);
        }
        try {
            ModContainer container = Loader.instance().getIndexedModList().get(modId);
            if (container == null) {
                return ProbeResult.absent(null);
            }
            String version = container.getVersion();
            return ProbeResult.present(version);
        } catch (Throwable unavailable) {
            if (unavailable instanceof ThreadDeath) {
                throw (ThreadDeath) unavailable;
            }
            return ProbeResult.absent(null);
        }
    }
}
