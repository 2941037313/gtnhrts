package com.gtnhrts.mixins;

import com.gtnhrts.hud.RtsHudOverlay;
import net.minecraft.client.gui.GuiScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 当游戏内 GUI（聊天栏、暂停菜单、背包等）打开时，路由顶部居中的独立灵动岛胶囊
 * 及展开态 348x156 控制卡片上的鼠标点击，并干净拦截点击穿透。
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
