package com.rtsforeman.legacy.mixin.early;

import com.rtsforeman.legacy.navigation.control.NavigationInputBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.settings.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityPlayerSP.class)
public class MixinEntityPlayerSP {
    @Inject(method = "onLivingUpdate", at = @At("HEAD"))
    private void gtnhrts$onPreLivingUpdate(CallbackInfo ci) {
        if ((Object) this == Minecraft.getMinecraft().thePlayer) {
            NavigationInputBridge.onPrePlayerUpdate();
        }
    }

    @Inject(method = "onLivingUpdate", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/MovementInput;updatePlayerMoveState()V", shift = At.Shift.AFTER))
    private void gtnhrts$applyRtsTakeoff(CallbackInfo ci) {
        EntityPlayerSP player = (EntityPlayerSP) (Object) this;
        if (player == Minecraft.getMinecraft().thePlayer) {
            com.rtsforeman.legacy.building.topdown.client.pathfinding.RtsClientPathfinding.applyTakeoffInput(player);
        }
    }

    @Inject(method = "onLivingUpdate", at = @At("RETURN"))
    private void gtnhrts$onPostLivingUpdate(CallbackInfo ci) {
        if ((Object) this == Minecraft.getMinecraft().thePlayer) {
            NavigationInputBridge.onPostPlayerUpdate();
        }
    }

    @Redirect(
            method = "onLivingUpdate",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/settings/KeyBinding;getIsKeyPressed()Z"
            ),
            require = 0
    )
    private boolean gtnhrts$overrideSprintKey(KeyBinding keyBinding) {
        if ((Object) this == Minecraft.getMinecraft().thePlayer) {
            Boolean forced = NavigationInputBridge.getForcedSprint();
            if (forced != null) {
                return forced;
            }
        }
        return keyBinding.getIsKeyPressed();
    }
}
