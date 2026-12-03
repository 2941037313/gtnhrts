package com.gtnhrts.mixins;

import com.gtnhrts.hud.RtsHudOverlay;
import net.minecraft.client.gui.GuiScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Routes mouse clicks on the top-center standalone Dynamic Island pill &amp; expanded 348x156 control card
 * while in-game GUIs (Chat, Pause Menu, Inventory, etc.) are open, canceling click-through cleanly.
 */
@Mixin(GuiScreen.class)
public class MixinGuiScreen {
    @Inject(method = "handleMouseInput", at = @At("HEAD"), cancellable = true, require = 0)
    private void gtnhrts$handleDynamicIslandClick(CallbackInfo ci) {
        GuiScreen self = (GuiScreen) (Object) this;
        if (com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.get().handleGuiMouseInput(self)) {
            ci.cancel();
            return;
        }
        if (RtsHudOverlay.handleGuiScreenMouseClick(self)) {
            ci.cancel();
        }
    }

    @Inject(method = "handleKeyboardInput", at = @At("HEAD"), cancellable = true, require = 0)
    private void gtnhrts$handleStandalonePickerKeyboard(CallbackInfo ci) {
        if (com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.get()
                .handleGuiKeyboardInput((GuiScreen) (Object) this)) {
            ci.cancel();
        }
    }
}
