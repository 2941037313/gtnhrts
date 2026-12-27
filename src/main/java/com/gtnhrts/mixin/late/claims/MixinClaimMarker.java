package com.gtnhrts.mixin.late.claims;

import com.gtnhrts.compat.ServerUtilitiesClaims;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "serverutils.net.MessageClaimedChunksUpdate", remap = false)
public abstract class MixinClaimMarker implements ServerUtilitiesClaims.Hooked {
    @Shadow(remap = false) public int startX;
    @Shadow(remap = false) public int startZ;

    @Inject(method = "onMessage()V", at = @At("HEAD"), remap = false, cancellable = true, require = 1)
    private void gtnhrts$marker(CallbackInfo ci) {
        // 自己发出的同步标记不能移动玩家的地图或覆盖正在编辑的领地。
        if (ServerUtilitiesClaims.confirmMarker(startX, startZ)) ci.cancel();
    }
}
