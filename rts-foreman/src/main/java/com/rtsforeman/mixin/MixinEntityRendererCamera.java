package com.rtsforeman.mixin;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.entity.Entity;
import net.minecraft.util.AxisAlignedBB;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.rtsforeman.camera.CameraMode;
import com.rtsforeman.input.InputRouter;

/**
 * Vanilla excludes only renderViewEntity from the entity raycast. While the cursor camera uses
 * its own view entity, the real player stays in the world's entity list and would otherwise be
 * the first thing the view ray hits. Exclude the real player from that candidate list.
 */
@Mixin(EntityRenderer.class)
public abstract class MixinEntityRendererCamera {

    @Redirect(
        method = "getMouseOver",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/WorldClient;getEntitiesWithinAABBExcludingEntity(Lnet/minecraft/entity/Entity;Lnet/minecraft/util/AxisAlignedBB;)Ljava/util/List;"))
    private List rtsforeman$excludeRealPlayer(WorldClient world, Entity excluded, AxisAlignedBB box) {
        List candidates = world.getEntitiesWithinAABBExcludingEntity(excluded, box);
        if (!CameraMode.isActive()) return candidates;

        Entity player = Minecraft.getMinecraft().thePlayer;
        if (player == null || candidates == null || candidates.isEmpty()) return candidates;

        List<Object> filtered = new ArrayList<Object>(candidates.size());
        for (Object candidate : candidates) {
            if (candidate != player) filtered.add(candidate);
        }
        return filtered;
    }

    /**
     * After vanilla's center-screen ray is computed, replace it with the block under the visible
     * cursor. This makes the block-selection outline and left-click digging follow the cursor.
     * Far targets are intentionally left as null so vanilla mining never becomes remote mining.
     */
    @Inject(method = "getMouseOver", at = @At("TAIL"))
    private void rtsforeman$cursorHit(float partialTicks, CallbackInfo ci) {
        InputRouter.afterGetMouseOver(Minecraft.getMinecraft(), partialTicks);
    }
}
