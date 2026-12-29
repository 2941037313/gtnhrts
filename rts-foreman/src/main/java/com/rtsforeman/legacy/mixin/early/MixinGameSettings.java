package com.rtsforeman.legacy.mixin.early;

import com.rtsforeman.legacy.client.AutoInputGuard;
import com.rtsforeman.legacy.navigation.control.NavigationInputBridge;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.settings.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameSettings.class)
public class MixinGameSettings {
    /**
     * 允许直接轮询 {@code GameSettings.isKeyDown} 的 IC2 {@code KeyboardClient.sendKeyUpdate()}
     * 感知导航系统的跳跃/前进/潜行/疾跑按键状态（从而驱动 IC2 喷气背包、量子套与纳米套），
     * 同时防止模拟的潜行状态泄漏到交互式 GUI（NEI / 背包）中。
     */
    @Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true, require = 0)
    private static void gtnhrts$overrideIsKeyDown(KeyBinding keyBinding, CallbackInfoReturnable<Boolean> cir) {
        if (NavigationInputBridge.isActive() && keyBinding != null) {
            Boolean forced = NavigationInputBridge.getForcedKeyBinding(keyBinding);
            if (forced != null && AutoInputGuard.shouldAllowNavigationKeyOverride(keyBinding)) {
                cir.setReturnValue(forced);
                return;
            }
        }
        if (AutoInputGuard.blocksPhysicalPlayerBinding(keyBinding)) cir.setReturnValue(false);
    }
}
