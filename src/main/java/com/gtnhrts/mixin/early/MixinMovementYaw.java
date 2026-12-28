package com.gtnhrts.mixin.early;

import com.gtnhrts.navigation.control.NavigationInputBridge;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 装备在原版行走逻辑外也会调用 moveFlying。只替换计算方向，保留镜头和装备自己的加速度。 */
@Mixin(Entity.class)
public abstract class MixinMovementYaw {
    @ModifyExpressionValue(method = "moveFlying", at = @At(value = "FIELD",
            target = "Lnet/minecraft/entity/Entity;rotationYaw:F"))
    private float gtnhrts$movementYaw(float original) {
        Float yaw = NavigationInputBridge.getOverrideMoveYaw();
        return yaw != null && (Object) this == Minecraft.getMinecraft().thePlayer ? yaw : original;
    }
}
