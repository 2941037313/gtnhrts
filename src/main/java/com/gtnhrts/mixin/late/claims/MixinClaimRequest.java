package com.gtnhrts.mixin.late.claims;

import com.gtnhrts.compat.ServerUtilitiesClaims;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "serverutils.net.MessageNavigatorRequest", remap = false)
public abstract class MixinClaimRequest implements ServerUtilitiesClaims.Hooked {
    // 原生答复不带查询边界。记录请求的先后，区分地图平移、单格修改和工作范围刷新。
    @Inject(method = "<init>(IIII)V", at = @At("RETURN"), remap = false, require = 1)
    private void gtnhrts$claimRequest(int minX, int maxX, int minZ, int maxZ, CallbackInfo ci) {
        ServerUtilitiesClaims.requested(minX, maxX, minZ, maxZ);
    }
}
