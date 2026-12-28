package com.gtnhrts.mixin.early;

import com.gtnhrts.navigation.control.NavigationInputBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.EntityLivingBase;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(EntityLivingBase.class)
public abstract class MixinEntityLivingBase {

    @Redirect(
            method = "jump",
            at = @At(
                    value = "FIELD",
                    opcode = Opcodes.GETFIELD,
                    target = "Lnet/minecraft/entity/EntityLivingBase;rotationYaw:F"
            ),
            require = 0
    )
    private float gtnhrts$overrideJumpYaw(EntityLivingBase self) {
        if (self == Minecraft.getMinecraft().thePlayer) {
            Float yaw = NavigationInputBridge.getOverrideMoveYaw();
            if (yaw != null) {
                return yaw;
            }
        }
        return self.rotationYaw;
    }
}
