package com.gtnhrts.mixin.late.ae2;

import appeng.client.gui.implementations.GuiMEMonitorable;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "appeng.core.sync.packets.PacketMEInventoryUpdate", remap = false)
public abstract class MixinPacketMEInventoryUpdate {
    @Unique private GuiContainer gtnhrts$recipient;

    // 只改变库存包的接收者，前台的背包、NEI 页面和鼠标焦点保持由玩家控制。
    @ModifyVariable(method = "clientPacketData", at = @At("STORE"), ordinal = 0, remap = false)
    private GuiScreen gtnhrts$routeInventoryUpdate(GuiScreen visible) {
        GuiContainer hidden = HeadlessContainerHelper.getActiveHeadlessGui();
        Minecraft mc = Minecraft.getMinecraft();
        GuiScreen recipient = hidden instanceof GuiMEMonitorable && mc.thePlayer != null
                && hidden.inventorySlots == mc.thePlayer.openContainer ? hidden : visible;
        gtnhrts$recipient = recipient instanceof GuiMEMonitorable terminal ? terminal : null;
        return recipient;
    }

    // 原生方法成功应用这一包后才通知读端。空包也会调用 postUpdate，但并不存在末包标志。
    @Inject(method = "clientPacketData", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lappeng/client/gui/implementations/GuiMEMonitorable;postUpdate(Ljava/util/List;)V",
            remap = false), remap = false, require = 0)
    private void gtnhrts$inventoryApplied(CallbackInfo ci) {
        UnifiedStorageBridge.onAe2InventoryApplied(gtnhrts$recipient);
        gtnhrts$recipient = null;
    }
}
