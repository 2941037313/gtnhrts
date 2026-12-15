package com.gtnhrts.mixin.early;

import com.gtnhrts.production.execution.actions.NasaClickReceipt;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C0EPacketClickWindow;
import net.minecraft.network.play.server.S32PacketConfirmTransaction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 旁观原版发送与回执，不接管原版逻辑；无 NASA 订单时不记录任何信息。 */
@Mixin(NetHandlerPlayClient.class)
public abstract class MixinNasaClickReceipt {
    @Inject(method = "addToSendQueue", at = @At("HEAD"))
    private void gtnhrts$nasaSent(Packet packet, CallbackInfo ci) {
        if (!NasaClickReceipt.active() || !(packet instanceof C0EPacketClickWindow)) return;
        C0EPacketClickWindow click = (C0EPacketClickWindow) packet;
        NasaClickReceipt.sent(this, click.func_149548_c(), click.func_149544_d(),
                click.func_149543_e(), click.func_149542_h(), click.func_149547_f());
    }

    @Inject(method = "handleConfirmTransaction", at = @At("RETURN"))
    private void gtnhrts$nasaConfirmed(S32PacketConfirmTransaction ack, CallbackInfo ci) {
        if (NasaClickReceipt.active()) {
            NasaClickReceipt.confirmed(this, ack.func_148889_c(), ack.func_148890_d(), ack.func_148888_e());
        }
    }
}
