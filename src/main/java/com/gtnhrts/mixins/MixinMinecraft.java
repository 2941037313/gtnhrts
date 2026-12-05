package com.gtnhrts.mixins;

import com.gtnhrts.client.AutoInputGuard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(Minecraft.class)
public class MixinMinecraft {
    /**
     * Keep in-world block breaking alive when non-interactive overlays are up while Baritone is active,
     * without leaking raw world inputs into GuiChat, GuiIngameMenu, GuiInventory, NEI GuiRecipe, or RTS screens
     * (entity movement updates already tick cleanly via {@code theWorld.updateEntities()}).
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
        return AutoInputGuard.shouldAllowUserInputWhilePathing((Minecraft) (Object) this, screen);
    }
}
