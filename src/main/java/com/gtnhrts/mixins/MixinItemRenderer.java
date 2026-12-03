package com.gtnhrts.mixins;

import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import net.minecraft.client.renderer.ItemRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hides first-person held item / offhand / vignette overlays in 3D RTS camera mode across
 * vanilla rendering, Backhand offhand hooks, and Angelica Iris HandRenderer.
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
