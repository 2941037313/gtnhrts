package com.rtsforeman.legacy.mixin.early;

import com.rtsforeman.legacy.navigation.control.NavigationInputBridge;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 防止在导航系统合法挖掘方块期间（尤其是游戏窗口失去焦点或物理鼠标左键未按住时），
 * 原版 {@code Minecraft.func_147115_a(false)} 每 tick 重置方块挖掘进度。
 */
@Mixin(PlayerControllerMP.class)
public class MixinPlayerControllerMPGuard {
    @Inject(method = "resetBlockRemoving", at = @At("HEAD"), cancellable = true)
    private void gtnhrts$guardResetBlockRemoving(CallbackInfo ci) {
        if (NavigationInputBridge.isBreakingBlock()) {
            ci.cancel();
        }
    }
}
