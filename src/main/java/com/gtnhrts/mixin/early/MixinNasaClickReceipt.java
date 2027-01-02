package com.gtnhrts.mixin.early;

import com.gtnhrts.production.execution.actions.CastingPickup;
import com.gtnhrts.production.execution.actions.NasaClickReceipt;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.ManualDelivery;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.window.IntegratedMachineSync;
import com.gtnhrts.interaction.window.InventoryReturnSync;
import com.gtnhrts.interaction.click.PortClickReceipt;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.Minecraft;
import net.minecraft.network.play.server.S23PacketBlockChange;
import net.minecraft.network.play.server.S2FPacketSetSlot;
import net.minecraft.network.play.server.S30PacketWindowItems;
import com.gtnhrts.interaction.window.ChestWindowSync;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C08PacketPlayerBlockPlacement;
import net.minecraft.network.play.client.C0EPacketClickWindow;
import net.minecraft.network.play.server.S32PacketConfirmTransaction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 只旁观原版点击和回执，不改写网络包。 */
@Mixin(NetHandlerPlayClient.class)
public abstract class MixinNasaClickReceipt {
    @Inject(method = "addToSendQueue", at = @At("HEAD"))
    private void gtnhrts$nasaSent(Packet packet, CallbackInfo ci) {
        if (packet instanceof C08PacketPlayerBlockPlacement use) {
            HeadlessContainerHelper.observeBlockUse(this, use);
        }
        if (!(packet instanceof C0EPacketClickWindow)) return;
        C0EPacketClickWindow click = (C0EPacketClickWindow) packet;
        if (ClickReceipts.dispatching()) {
            ClickReceipts.live().sent(this, click.func_149548_c(), click.func_149544_d(),
                    click.func_149543_e(), click.func_149542_h(), click.func_149547_f());
        } else {
            ManualDelivery.live().sent(this, click.func_149548_c(), click.func_149547_f());
        }
        if (NasaClickReceipt.active()) {
            NasaClickReceipt.sent(this, click.func_149548_c(), click.func_149544_d(),
                    click.func_149543_e(), click.func_149542_h(), click.func_149547_f());
        }
        if (PortClickReceipt.active()) PortClickReceipt.sent(this, click.func_149548_c(), click.func_149547_f());
    }

    @Inject(method = "handleCloseWindow", at = @At("HEAD"), require = 0)
    private void gtnhrts$observeClose(net.minecraft.network.play.server.S2EPacketCloseWindow packet, CallbackInfo ci) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.thePlayer != null && mc.thePlayer.sendQueue == (Object) this)
            HeadlessContainerHelper.serverClosing(mc.thePlayer.openContainer);
    }

    @Inject(method = "handleWindowItems", at = @At("RETURN"), require = 0)
    private void gtnhrts$chestReceived(S30PacketWindowItems packet, CallbackInfo ci) {
        if (packet.func_148910_d() == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer != null && (Object) mc.getNetHandler() == this) {
            int number = packet.func_148911_c();
            var window = number == 0 ? mc.thePlayer.inventoryContainer : mc.thePlayer.openContainer;
            int size = packet.func_148910_d().length;
            ChestWindowSync.applied(window, number, size);
            if (window != null && window.windowId == number && window.inventorySlots.size() == size) {
                if (number == 0) InventoryReturnSync.windowApplied(window);
                ClickReceipts.live().windowApplied(this, window, number);
                IntegratedMachineSync.windowApplied(this, window, number, packet);
            }
        }
    }

    @Inject(method = "handleSetSlot", at = @At("RETURN"))
    private void gtnhrts$slotReceived(S2FPacketSetSlot packet, CallbackInfo ci) {
        int number = packet.func_149175_c();
        if (number != 0 && (number != -1 || packet.func_149173_d() != -1)) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || (Object) mc.getNetHandler() != this) return;
        var open = mc.thePlayer.openContainer;
        if (number == 0) {
            InventoryReturnSync.slotApplied(mc.thePlayer.inventoryContainer, packet.func_149173_d());
            return;
        }
        IntegratedMachineSync.cursorApplied(this, open, packet);
        ClickReceipts.live().cursorApplied(this, open == null || open.windowId == 0
                ? mc.thePlayer.inventoryContainer : open);
    }

    @Inject(method = "handleBlockChange", at = @At("RETURN"), require = 0)
    private void gtnhrts$castingBlockChanged(S23PacketBlockChange packet, CallbackInfo ci) {
        int x = packet.func_148879_d(), y = packet.func_148878_e(), z = packet.func_148877_f();
        CastingPickup.blockChanged(this, x, y, z);
        HeadlessContainerHelper.blockChanged(this, x, y, z);
    }

    @Inject(method = "handleConfirmTransaction", at = @At("RETURN"))
    private void gtnhrts$nasaConfirmed(S32PacketConfirmTransaction ack, CallbackInfo ci) {
        ClickReceipts.live().confirmed(this, ack.func_148889_c(), ack.func_148890_d(), ack.func_148888_e());
        ManualDelivery.live().confirmed(this, ack.func_148889_c(), ack.func_148890_d(), ack.func_148888_e());
        if (NasaClickReceipt.active()) {
            NasaClickReceipt.confirmed(this, ack.func_148889_c(), ack.func_148890_d(), ack.func_148888_e());
        }
        if (PortClickReceipt.active()) {
            PortClickReceipt.confirmed(this, ack.func_148889_c(), ack.func_148890_d(), ack.func_148888_e());
        }
    }
}
