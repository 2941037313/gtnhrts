package com.gtnhrts.mixin.late.ae2;

import appeng.client.gui.implementations.GuiMEMonitorable;
import appeng.core.sync.packets.PacketMonitorableTypeFilter;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 和库存包一样，交给实际打开的终端处理。保留服务端设置，不主动切换物品或流体通道。 */
@Pseudo
@Mixin(targets = "appeng.core.sync.packets.PacketMonitorableTypeFilter", remap = false)
public abstract class MixinPacketMonitorableTypeFilter {
    @Inject(method = "clientPacketData", at = @At("HEAD"), cancellable = true, remap = false)
    private void gtnhrts$routeTypeFilter(CallbackInfo ci) {
        GuiContainer hidden = HeadlessContainerHelper.getActiveHeadlessGui();
        Minecraft mc = Minecraft.getMinecraft();
        if (hidden instanceof GuiMEMonitorable terminal && mc.thePlayer != null
                && hidden.inventorySlots == mc.thePlayer.openContainer) {
            var packet = (PacketMonitorableTypeFilter) (Object) this;
            if (packet.windowId == -1 || packet.windowId == hidden.inventorySlots.windowId)
                terminal.updateTypeFilters(packet.map);
            ci.cancel();
        }
    }
}
