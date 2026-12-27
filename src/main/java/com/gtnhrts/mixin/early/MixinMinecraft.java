package com.gtnhrts.mixin.early;

import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class MixinMinecraft {
    // 玩家使用键（包括重绑定）经过原版入口；自动取料直接调用 PlayerControllerMP。
    @Inject(method = "func_147121_ag()V", at = @At("HEAD"), cancellable = true)
    private void gtnhrts$markPlayerUse(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        if (mc.currentScreen == null && mc.thePlayer != null) {
            if (!HeadlessContainerHelper.beginPlayerUse(mc)) ci.cancel();
        }
    }

    @Inject(method = "func_147121_ag()V", at = @At("RETURN"))
    private void gtnhrts$endPlayerUse(CallbackInfo ci) {
        HeadlessContainerHelper.endPlayerUse();
    }

    /**
     * 当导航系统处于运行状态且前台仅有非交互式叠加界面时，保持世界内方块挖掘持续不断开；
     * 同时严防原始世界输入泄漏到 GuiChat、GuiIngameMenu、GuiInventory、NEI GuiRecipe 或 RTS 界面中
     * （实体移动更新已由 {@code theWorld.updateEntities()} 正常每 tick 驱动）。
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
