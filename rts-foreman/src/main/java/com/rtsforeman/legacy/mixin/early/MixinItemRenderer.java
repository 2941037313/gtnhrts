package com.rtsforeman.legacy.mixin.early;

import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import net.minecraft.client.renderer.ItemRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在 3D RTS 自由视角模式下隐藏第一人称手持物品、副手物品与暗角叠加层，
 * 同时兼容原版渲染、Backhand 副手钩子以及 Angelica Iris HandRenderer。
 */
@Mixin(ItemRenderer.class)
public abstract class MixinItemRenderer {
    @Inject(method = "renderItemInFirstPerson", at = @At("HEAD"), cancellable = true)
    private void gtnhrts$hideHandInRts(float partialTicks, CallbackInfo ci) {
        if (ClientRtsController.get().isEnabled()) {
            ci.cancel();
        }
    }

    @Inject(method = "renderOverlays", at = @At("HEAD"), cancellable = true)
    private void gtnhrts$hideOverlaysInRts(float partialTicks, CallbackInfo ci) {
        if (ClientRtsController.get().isEnabled()) {
            ci.cancel();
        }
    }
}
