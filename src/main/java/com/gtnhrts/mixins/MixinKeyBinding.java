package com.gtnhrts.mixins;

import com.gtnhrts.baritone.control.BaritoneHookBridge;
import com.gtnhrts.client.AutoInputGuard;
import net.minecraft.client.settings.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(KeyBinding.class)
public class MixinKeyBinding {
    /**
     * 允许直接轮询 {@code KeyBinding.getIsKeyPressed()} 的 GTNH 飞行/机动性模组
     * （探险家背包直升机背包、重力装甲高级喷气背包 / 高级纳米胸甲 / 重力胸甲）
     * 正常响应 Baritone 移动输入，同时防止模拟潜行键泄漏到交互式 GUI 中。
     */
    @Inject(method = "getIsKeyPressed", at = @At("HEAD"), cancellable = true, require = 0)
    private void gtnhrts$overrideKeyPressed(CallbackInfoReturnable<Boolean> cir) {
        if (BaritoneHookBridge.isActive()) {
            Boolean forced = BaritoneHookBridge.getForcedKeyBinding(this);
            if (forced != null && AutoInputGuard.shouldAllowBaritoneKeyOverride((KeyBinding) (Object) this)) {
                cir.setReturnValue(forced);
            }
        }
    }
}
