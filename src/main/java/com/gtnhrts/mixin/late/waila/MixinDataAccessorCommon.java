package com.gtnhrts.mixin.late.waila;

import com.gtnhrts.world.WailaTelemetry;
import net.minecraft.nbt.NBTTagCompound;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * WAILA 回包在 Netty 线程写入 DataAccessorCommon 时旁听一份。这样即使 HUD 随后调用
 * set() 清掉 remoteNbt，遥测采集也不会漏包。
 */
@Pseudo
@Mixin(targets = "mcp.mobius.waila.api.impl.DataAccessorCommon", remap = false)
public abstract class MixinDataAccessorCommon {
    @Inject(method = "setNBTData", at = @At("HEAD"), remap = false, require = 0)
    private void gtnhrts$captureWailaNbt(NBTTagCompound tag, CallbackInfo ci) {
        WailaTelemetry.get().onResponse(tag);
    }
}
