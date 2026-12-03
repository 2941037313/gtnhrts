package com.gtnhrts.latemixins.muonium;

import com.gtnhrts.ui.island.MuoniumIslandBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Optional non-invasive hook into MuoniumPlayer v2.7.1-gtnh.3's {@code IslandAmbientStatus.capture(long)}.
 *
 * <p>Lives in dedicated late-mixin package {@code com.gtnhrts.latemixins.muonium} (distinct from
 * {@code com.gtnhrts.mixins.*}) so there is zero Mixin package ownership conflict.</p>
 */
@Pseudo
@Mixin(targets = "com.muoniumplayer.core.rendering.IslandAmbientStatus", remap = false)
public final class MixinMuoniumIslandAmbientStatus {

    @Inject(
            method = "capture(J)Lcom/muoniumplayer/core/rendering/IslandAmbientStatus$Snapshot;",
            at = @At("HEAD"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private static void gtnhrts$injectRtsAmbientPage(long now, CallbackInfoReturnable<Object> cir) {
        MuoniumIslandBridge.onMuoniumAmbientCapture(now, cir);
    }
}
