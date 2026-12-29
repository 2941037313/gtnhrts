package com.rtsforeman.legacy.mixin.late.muonium;

import com.rtsforeman.legacy.ui.island.MuoniumIslandBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 针对 MuoniumPlayer v2.7.1-gtnh.3 {@code IslandAmbientStatus.capture(long)} 的可选非侵入式钩子。
 *
 * <p>位于独立的延迟 Mixin 包 {@code com.rtsforeman.legacy.mixin.late.muonium}（与 {@code com.rtsforeman.legacy.mixin.early.*} 分离），
 * 避免任何 Mixin 包归属冲突。</p>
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
