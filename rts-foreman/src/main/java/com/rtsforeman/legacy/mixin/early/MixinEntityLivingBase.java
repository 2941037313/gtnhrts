package com.rtsforeman.legacy.mixin.early;

import com.rtsforeman.legacy.navigation.control.NavigationInputBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.world.World;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(EntityLivingBase.class)
public abstract class MixinEntityLivingBase extends Entity {
    protected MixinEntityLivingBase(World world) {
        super(world);
    }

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

    @Redirect(
            method = "moveEntityWithHeading",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/entity/EntityLivingBase;moveFlying(FFF)V"
            ),
            require = 0
    )
    private void gtnhrts$overrideMoveFlying(EntityLivingBase self, float strafe, float forward, float friction) {
        if (self == Minecraft.getMinecraft().thePlayer) {
            Float yaw = NavigationInputBridge.getOverrideMoveYaw();
            if (yaw != null) {
                float origYaw = this.rotationYaw;
                this.rotationYaw = yaw;
                this.moveFlying(strafe, forward, friction);
                this.rotationYaw = origYaw;
                return;
            }
        }
        this.moveFlying(strafe, forward, friction);
    }
}
