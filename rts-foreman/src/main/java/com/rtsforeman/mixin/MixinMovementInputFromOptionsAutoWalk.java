package com.rtsforeman.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.util.MovementInputFromOptions;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.rtsforeman.camera.CameraMode;

/** Only translate physical WASD in cursor view. Navigation owns its own input object. */
@Mixin(MovementInputFromOptions.class)
public abstract class MixinMovementInputFromOptionsAutoWalk {

    @Inject(method = "updatePlayerMoveState", at = @At("RETURN"))
    private void rtsforeman$overrideAutoWalkInput(CallbackInfo ci) {
        MovementInputFromOptions self = (MovementInputFromOptions) (Object) this;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.thePlayer != null && self == mc.thePlayer.movementInput) {
            CameraMode.get().applyCameraRelativeMovement(mc, self);
        }
    }
}
