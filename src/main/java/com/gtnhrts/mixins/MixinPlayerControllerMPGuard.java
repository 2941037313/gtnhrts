package com.gtnhrts.mixins;

import com.gtnhrts.baritone.control.BaritoneHookBridge;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents vanilla {@code Minecraft.func_147115_a(false)} from resetting block-breaking progress
 * every tick while Baritone is legitimately mining a block (especially when the window is unfocused
 * or physical LMB is not held down).
 */
@Mixin(PlayerControllerMP.class)
public class MixinPlayerControllerMPGuard {
    @Inject(method = "resetBlockRemoving", at = @At("HEAD"), cancellable = true)
    private void gtnhrts$guardResetBlockRemoving(CallbackInfo ci) {
        if (BaritoneHookBridge.isBreakingBlock()) {
            ci.cancel();
        }
    }
}
