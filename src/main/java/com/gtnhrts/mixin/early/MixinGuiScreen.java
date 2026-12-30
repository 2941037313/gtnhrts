package com.gtnhrts.mixin.early;

import com.gtnhrts.ui.hud.RtsHudOverlay;
import com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay;
import net.minecraft.client.gui.GuiScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 数量输入框优先；浮窗只接管从自身范围内开始的鼠标操作。 */
@Mixin(GuiScreen.class)
public class MixinGuiScreen {
    @Inject(method = "handleMouseInput", at = @At("HEAD"), cancellable = true, require = 0)
    private void gtnhrts$handleDynamicIslandInput(CallbackInfo ci) {
        GuiScreen self = (GuiScreen) (Object) this;
        if (StandaloneQuantityPickerOverlay.get().handleGuiMouseInput(self)) {
            ci.cancel();
            return;
        }
        if (RtsHudOverlay.handleGuiScreenMouseInput(self)) {
            ci.cancel();
        }
    }

    @Inject(method = "handleKeyboardInput", at = @At("HEAD"), cancellable = true, require = 0)
    private void gtnhrts$handleStandalonePickerKeyboard(CallbackInfo ci) {
        GuiScreen gui = (GuiScreen) (Object) this;
        if (StandaloneQuantityPickerOverlay.get().handleGuiKeyboardInput(gui)
                || com.gtnhrts.features.thaumcraft.Tc4ResearchAutoController.get().handleResearchKey(gui)) {
            ci.cancel();
        }
    }
}
