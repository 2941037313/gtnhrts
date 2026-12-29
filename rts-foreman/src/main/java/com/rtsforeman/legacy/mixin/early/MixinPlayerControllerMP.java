package com.rtsforeman.legacy.mixin.early;

import net.minecraft.client.multiplayer.PlayerControllerMP;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(PlayerControllerMP.class)
public interface MixinPlayerControllerMP {
    @Accessor("isHittingBlock")
    boolean gtnhrts$isHittingBlock();

    @Accessor("isHittingBlock")
    void gtnhrts$setIsHittingBlock(boolean value);

    @Accessor("curBlockDamageMP")
    float gtnhrts$getBlockDamage();

    @Accessor("currentBlockY")
    int gtnhrts$getCurrentBlockY();

    @Invoker("syncCurrentPlayItem")
    void gtnhrts$syncCurrentPlayItem();
}
