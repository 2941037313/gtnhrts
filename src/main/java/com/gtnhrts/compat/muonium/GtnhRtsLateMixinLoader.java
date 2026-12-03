package com.gtnhrts.compat.muonium;

import com.gtnewhorizon.gtnhmixins.ILateMixinLoader;
import com.gtnewhorizon.gtnhmixins.LateMixin;

import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Optional GTNH Late Mixin loader for seamless MuoniumPlayer v2.7.1-gtnh.3 Dynamic Island integration.
 *
 * <p>Placed intentionally outside {@code com.gtnhrts.mixins.*} so SpongePowered Mixin allows direct
 * classloading during FML late-mixin discovery. Only loads {@code MixinMuoniumIslandAmbientStatus}
 * when MuoniumPlayer ({@code modid = "muonium"}) is present in the client mods folder.</p>
 */
@LateMixin
public final class GtnhRtsLateMixinLoader implements ILateMixinLoader {

    @Override
    public String getMixinConfig() {
        return "mixins.gtnhrts_late.json";
    }

    @Override
    public List<String> getMixins(Set<String> loadedMods) {
        if (loadedMods != null && loadedMods.contains("muonium")) {
            return Collections.singletonList("MixinMuoniumIslandAmbientStatus");
        }
        return Collections.emptyList();
    }
}
