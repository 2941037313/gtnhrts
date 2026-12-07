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
     * 当 Baritone 处于运行状态且前台仅有非交互式叠加界面时，保持世界内方块挖掘持续不断开；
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
