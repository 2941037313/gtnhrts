package com.rtsforeman.legacy.mixin.early;

import com.rtsforeman.legacy.production.execution.actions.NasaClickReceipt;
import com.rtsforeman.legacy.production.execution.actions.PortClickReceipt;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C0EPacketClickWindow;
import net.minecraft.network.play.server.S32PacketConfirmTransaction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 只旁观 NASA 工作台或外置箱动作的原版点击和回执，不改写网络包。 */
@Mixin(NetHandlerPlayClient.class)
public abstract class MixinNasaClickReceipt {
    @Inject(method = "addToSendQueue", at = @At("HEAD"))
    private void gtnhrts$nasaSent(Packet packet, CallbackInfo ci) {
        if ((!NasaClickReceipt.active() && !PortClickReceipt.active()) || !(packet instanceof C0EPacketClickWindow)) return;
        C0EPacketClickWindow click = (C0EPacketClickWindow) packet;
        if (NasaClickReceipt.active()) {
            NasaClickReceipt.sent(this, click.func_149548_c(), click.func_149544_d(),
                    click.func_149543_e(), click.func_149542_h(), click.func_149547_f());
        }
        if (PortClickReceipt.active()) PortClickReceipt.sent(this, click.func_149548_c(), click.func_149547_f());
    }

    @Inject(method = "handleConfirmTransaction", at = @At("RETURN"))
    private void gtnhrts$nasaConfirmed(S32PacketConfirmTransaction ack, CallbackInfo ci) {
        if (NasaClickReceipt.active()) {
            NasaClickReceipt.confirmed(this, ack.func_148889_c(), ack.func_148890_d(), ack.func_148888_e());
        }
        if (PortClickReceipt.active()) {
            PortClickReceipt.confirmed(this, ack.func_148889_c(), ack.func_148890_d(), ack.func_148888_e());
        }
    }
}
