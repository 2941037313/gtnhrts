package com.rtsforeman.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.rtsforeman.camera.CameraMode;

/** While the cursor view is active, mouse movement must not rotate the local player. */
@Mixin(Entity.class)
public abstract class MixinEntityMouseLook {

    @Inject(method = "setAngles", at = @At("HEAD"), cancellable = true)
    private void rtsforeman$suppressMouseLook(float deltaYaw, float deltaPitch, CallbackInfo ci) {
        if (CameraMode.shouldSuppressMouseLook(Minecraft.getMinecraft(), this)) {
            ci.cancel();
        }
    }
}
