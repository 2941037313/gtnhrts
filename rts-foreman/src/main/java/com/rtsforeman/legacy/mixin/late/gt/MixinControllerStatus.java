package com.rtsforeman.legacy.mixin.late.gt;

import com.rtsforeman.legacy.world.ControllerStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 时间戳随控制器实例失效。只读取客户端世界对应实例，不访问内置服务端。 */
@Pseudo
@Mixin(targets = "gregtech.api.metatileentity.implementations.MTEMultiBlockBase", remap = false)
public abstract class MixinControllerStatus implements ControllerStatus {
    @Unique private volatile long gtnhrts$updated;

    @Inject(method = "setErrorDisplayID(I)V", at = @At("RETURN"), require = 0, remap = false)
    private void gtnhrts$receivedStatus(int value, CallbackInfo ci) {
        gtnhrts$updated = System.nanoTime();
    }

    @Override
    public long gtnhrts$statusTime() {
        return gtnhrts$updated;
    }
}
