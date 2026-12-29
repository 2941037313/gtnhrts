package com.rtsforeman.mixin;

import net.minecraft.client.renderer.EntityRenderer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Access to vanilla third-person boom length used by the cursor-orbit camera. */
@Mixin(EntityRenderer.class)
public interface CameraEntityRendererAccess {

    @Accessor("thirdPersonDistance")
    float rtsforeman$getThirdPersonDistance();

    @Accessor("thirdPersonDistance")
    void rtsforeman$setThirdPersonDistance(float value);

    /** Actual field-of-view (including sprint/slowness modifiers); needed for cursor ray math. */
    @Invoker("getFOVModifier")
    float rtsforeman$getFovModifier(float partialTicks, boolean useFovSetting);
}
