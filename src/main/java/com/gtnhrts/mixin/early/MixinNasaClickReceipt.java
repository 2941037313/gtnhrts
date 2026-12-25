package com.gtnhrts.mixin.early;

import com.gtnhrts.production.execution.actions.NasaClickReceipt;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.execution.actions.PortClickReceipt;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.Minecraft;
import net.minecraft.network.play.server.S30PacketWindowItems;
import com.gtnhrts.production.execution.gui.ChestWindowSync;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C08PacketPlayerBlockPlacement;
import net.minecraft.network.play.client.C0EPacketClickWindow;
import net.minecraft.network.play.server.S32PacketConfirmTransaction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 只旁观自动操作的原版点击和回执，不改写网络包。 */
@Mixin(NetHandlerPlayClient.class)
public abstract class MixinNasaClickReceipt {
    @Inject(method = "addToSendQueue", at = @At("HEAD"))
    private void gtnhrts$nasaSent(Packet packet, CallbackInfo ci) {
        if (packet instanceof C08PacketPlayerBlockPlacement use && !ClickReceipts.dispatching()) {
            HeadlessContainerHelper.observePlayerUse(this, use);
        }
        if (!(packet instanceof C0EPacketClickWindow)) return;
        C0EPacketClickWindow click = (C0EPacketClickWindow) packet;
        if (ClickReceipts.dispatching()) {
            ClickReceipts.live().sent(this, click.func_149548_c(), click.func_149544_d(),
                    click.func_149543_e(), click.func_149542_h(), click.func_149547_f());
        }
        if (NasaClickReceipt.active()) {
            NasaClickReceipt.sent(this, click.func_149548_c(), click.func_149544_d(),
                    click.func_149543_e(), click.func_149542_h(), click.func_149547_f());
        }
        if (PortClickReceipt.active()) PortClickReceipt.sent(this, click.func_149548_c(), click.func_149547_f());
    }

    @Inject(method = "handleWindowItems", at = @At("RETURN"), require = 0)
    private void gtnhrts$chestReceived(S30PacketWindowItems packet, CallbackInfo ci) {
        if (packet.func_148911_c() <= 0 || packet.func_148910_d() == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer != null && (Object) mc.getNetHandler() == this) {
            ChestWindowSync.applied(mc.thePlayer.openContainer, packet.func_148911_c(), packet.func_148910_d().length);
        }
    }

    @Inject(method = "handleConfirmTransaction", at = @At("RETURN"))
    private void gtnhrts$nasaConfirmed(S32PacketConfirmTransaction ack, CallbackInfo ci) {
        ClickReceipts.live().confirmed(this, ack.func_148889_c(), ack.func_148890_d(), ack.func_148888_e());
        if (NasaClickReceipt.active()) {
            NasaClickReceipt.confirmed(this, ack.func_148889_c(), ack.func_148890_d(), ack.func_148888_e());
        }
        if (PortClickReceipt.active()) {
            PortClickReceipt.confirmed(this, ack.func_148889_c(), ack.func_148890_d(), ack.func_148888_e());
        }
    }
}
