package com.rtsforeman.legacy.mixin.late.ae2;

import appeng.client.gui.implementations.GuiMEMonitorable;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Pseudo
@Mixin(targets = "appeng.core.sync.packets.PacketMEInventoryUpdate", remap = false)
public abstract class MixinPacketMEInventoryUpdate {
    // 只改变库存包的接收者，前台的背包、NEI 页面和鼠标焦点保持由玩家控制。
    @ModifyVariable(method = "clientPacketData", at = @At("STORE"), ordinal = 0, remap = false)
    private GuiScreen gtnhrts$routeInventoryUpdate(GuiScreen visible) {
        GuiContainer hidden = HeadlessContainerHelper.getActiveHeadlessGui();
        Minecraft mc = Minecraft.getMinecraft();
        if (hidden instanceof GuiMEMonitorable && mc.thePlayer != null
                && hidden.inventorySlots == mc.thePlayer.openContainer) {
            return hidden;
        }
        return visible;
    }
}
