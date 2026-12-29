package com.rtsforeman.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.InventoryPlayer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.rtsforeman.camera.CameraMode;
import com.rtsforeman.input.InputRouter;

/**
 * Vanilla mouse entry points for the cursor camera. Everything is routed through
 * {@link InputRouter}: HUD widgets get first refusal, then the world cursor logic in
 * {@code CameraInputRouter}. Middle-click pick-block stays suppressed while the camera is active.
 */
@Mixin(Minecraft.class)
public abstract class MixinMinecraftCameraInput {

    @Redirect(
        method = "runTick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/entity/player/InventoryPlayer;changeCurrentItem(I)V"))
    private void rtsforeman$wheel(InventoryPlayer inventory, int amount) {
        InputRouter.onWheel(inventory, amount);
    }

    @Inject(method = "func_147112_ai", at = @At("HEAD"), cancellable = true)
    private void rtsforeman$suppressPickBlock(CallbackInfo ci) {
        if (CameraMode.shouldSuppressPickBlock(Minecraft.getMinecraft())) ci.cancel();
    }

    /** Left click (attack / start digging): a HUD hit is consumed, otherwise vanilla digs. */
    @Inject(method = "func_147116_af", at = @At("HEAD"), cancellable = true)
    private void rtsforeman$gateAttackClick(CallbackInfo ci) {
        if (InputRouter.suppressWorldLeftClick()) ci.cancel();
    }

    /** Right click: HUD first, then the cursor world target (walk / open GUI). */
    @Inject(method = "func_147121_ag", at = @At("HEAD"), cancellable = true)
    private void rtsforeman$routeUseClick(CallbackInfo ci) {
        if (InputRouter.onWorldRightClick(Minecraft.getMinecraft())) ci.cancel();
    }

    /**
     * Held-left continuous digging: suppressed while the press landed on our HUD.
     *
     * <p>{@code func_147115_a(boolean)} is called every tick, also with {@code false} when the
     * attack key is not held. That false branch is the only place that clears
     * {@code leftClickCounter} and calls {@code resetBlockRemoving()}, so it must never be
     * cancelled — only real attack ticks may be swallowed by the HUD latch.</p>
     */
    @Inject(method = "func_147115_a", at = @At("HEAD"), cancellable = true)
    private void rtsforeman$gateAttackHold(boolean leftClick, CallbackInfo ci) {
        if (leftClick && InputRouter.suppressWorldLeftHold()) ci.cancel();
    }
}
