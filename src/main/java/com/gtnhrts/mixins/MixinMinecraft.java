package com.gtnhrts.mixins;

import com.gtnhrts.baritone.control.BaritoneHookBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(Minecraft.class)
public class MixinMinecraft {
    /**
     * Keep player movement ticks alive even when an RTS/chat/HUD screen is open while Baritone is active.
     */
    @Redirect(
            method = "runTick",
            at = @At(
                    value = "FIELD",
                    opcode = Opcodes.GETFIELD,
                    target = "Lnet/minecraft/client/gui/GuiScreen;allowUserInput:Z"
            ),
            require = 0
    )
    private boolean gtnhrts$allowUserInputWhilePathing(GuiScreen screen) {
        return (BaritoneHookBridge.isActive()
                && !(screen instanceof com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen)
                && !(screen instanceof com.gtnhrts.ui.screen.LiquidCommanderScreen))
                || screen.allowUserInput;
    }
}
