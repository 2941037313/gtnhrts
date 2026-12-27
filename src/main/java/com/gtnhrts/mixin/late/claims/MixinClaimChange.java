package com.gtnhrts.mixin.late.claims;

import com.gtnhrts.compat.ServerUtilitiesClaims;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import serverutils.net.MessageClaimedChunksModify;

import java.util.Collection;

@Pseudo
@Mixin(targets = "serverutils.net.MessageClaimedChunksModify", remap = false)
public abstract class MixinClaimChange {
    @Inject(method = "<init>(IIILjava/util/Collection;)V", at = @At("RETURN"), remap = false, require = 1)
    private void gtnhrts$claimsChanging(int x, int z, int action, Collection<?> chunks, CallbackInfo ci) {
        if (action == MessageClaimedChunksModify.CLAIM || action == MessageClaimedChunksModify.UNCLAIM)
            ServerUtilitiesClaims.claimsChanging();
    }
}
