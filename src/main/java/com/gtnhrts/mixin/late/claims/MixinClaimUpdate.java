package com.gtnhrts.mixin.late.claims;

import com.gtnhrts.compat.ServerUtilitiesClaims;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "serverutils.net.MessageNavigatorUpdate", remap = false)
public abstract class MixinClaimUpdate {
    @Inject(method = "onMessage", at = @At("RETURN"), remap = false, require = 0)
    private void gtnhrts$claimUpdate(CallbackInfo ci) {
        ServerUtilitiesClaims.received(this);
    }
}
