package com.gtnhrts.mixin.late.claims;

import com.gtnhrts.compat.ServerUtilitiesClaims;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import serverutils.lib.OtherMods;

@Pseudo
@Mixin(targets = "serverutils.net.MessageNavigatorUpdate", remap = false)
public abstract class MixinClaimUpdate implements ServerUtilitiesClaims.Hooked {
    @Inject(method = "onMessage()V", at = @At("HEAD"), remap = false, cancellable = true, require = 1)
    private void gtnhrts$claimUpdate(CallbackInfo ci) {
        // 2.5.4 原回调只负责更新可选的地图图层。双装时保留该回调。
        if (!OtherMods.isNavigatorLoaded()) ci.cancel();
        ServerUtilitiesClaims.received(this);
    }
}
