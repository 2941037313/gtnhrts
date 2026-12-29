package com.rtsforeman.legacy.mixin.early;

import net.minecraft.client.Minecraft;
import net.minecraft.util.Timer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Minecraft.class)
public interface MixinMinecraftAccessor {

    @Accessor("timer")
    Timer gtnhrts$getTimer();

    @Accessor("debugFPS")
    static int gtnhrts$getDebugFPS() {
        throw new AssertionError();
    }
}
