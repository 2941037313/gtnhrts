package com.gtnhrts.mixin.early;

import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.navigation.control.NavigationInputBridge;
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
     * 正常响应导航系统移动输入，同时防止模拟潜行键泄漏到交互式 GUI 中。
     */
    @Inject(method = "getIsKeyPressed", at = @At("HEAD"), cancellable = true, require = 0)
    private void gtnhrts$overrideKeyPressed(CallbackInfoReturnable<Boolean> cir) {
        // 只维持已经开始的这一口。结束、换手或取消后不能触发下一次使用。
        var mc = net.minecraft.client.Minecraft.getMinecraft();
        if (mc != null && mc.gameSettings != null && (Object) this == mc.gameSettings.keyBindUseItem
                && com.gtnhrts.features.bloodmagic.BloodMagicAutoController.get().holdingFood(mc)) {
            cir.setReturnValue(true);
            return;
        }
        if (NavigationInputBridge.isActive()) {
            Boolean forced = NavigationInputBridge.getForcedKeyBinding(this);
            if (forced != null && AutoInputGuard.shouldAllowNavigationKeyOverride((KeyBinding) (Object) this)) {
                cir.setReturnValue(forced);
                return;
            }
        }
        if (AutoInputGuard.blocksPhysicalPlayerBinding((KeyBinding) (Object) this)) cir.setReturnValue(false);
    }

    // 原版先消费本次按键，再拦截动作；解锁后不会补执行之前按下的丢弃或切栏键。
    @Inject(method = "isPressed", at = @At("RETURN"), cancellable = true)
    private void gtnhrts$guardPressedAction(CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() && AutoInputGuard.blocksPhysicalPlayerBinding((KeyBinding) (Object) this)) {
            cir.setReturnValue(false);
        }
    }
}
