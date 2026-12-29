package com.rtsforeman.legacy.building.topdown.mixin;

import com.rtsforeman.legacy.building.topdown.client.screen.culling.RtsCullingClientState;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.tileentity.TileEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 客户端范围剔除：隐藏盒内箱子、机器等方块实体（TESR）渲染（零分配快速路径）。
 */
@Mixin(TileEntityRendererDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @Inject(method = "renderTileEntity(Lnet/minecraft/tileentity/TileEntity;F)V",
            at = @At("HEAD"), cancellable = true)
    private void rtsbuilding$skipCulledBlockEntity(TileEntity tileEntity, float partialTicks,
            CallbackInfo ci) {
        if (tileEntity != null
                && RtsCullingClientState.shouldCull(tileEntity.xCoord, tileEntity.yCoord, tileEntity.zCoord)) {
            ci.cancel();
        }
    }
}
