package com.gtnhrts.mixin.early;

import com.gtnhrts.compat.FunctionalDrawer;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.play.server.S03PacketTimeUpdate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 旁观原版同步的总刻数，避免低 TPS 时误触抽屉的双击存入。 */
@Mixin(NetHandlerPlayClient.class)
public abstract class MixinDrawerServerTime implements FunctionalDrawer.ServerTime {
    @Unique private volatile long gtnhrts$drawerServerTick = Long.MIN_VALUE;

    @Inject(method = "handleTimeUpdate", at = @At("RETURN"))
    private void gtnhrts$drawerTime(S03PacketTimeUpdate update, CallbackInfo ci) {
        gtnhrts$drawerServerTick = update.func_149366_c();
    }

    @Override
    public long gtnhrts$lastServerTick() {
        return gtnhrts$drawerServerTick;
    }
}
