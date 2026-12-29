package com.gtnhrts.forge.mixin.window;

import com.gtnhrts.rts.automation.interact.window.WindowReceiptHook;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.item.ItemStack;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C0EPacketClickWindow;
import net.minecraft.network.play.server.S2FPacketSetSlot;
import net.minecraft.network.play.server.S30PacketWindowItems;
import net.minecraft.network.play.server.S32PacketConfirmTransaction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * W1a read-only click receipt observer (C10 {@code forge/mixin/<area>/} exception).
 *
 * <p>This mixin only observes already-built network packets and compare-only fields:
 * <ul>
 *   <li>C0E in {@code addToSendQueue}: records window/slot/button/mode/actionNumber for a click the
 *       automation bridge is sending; manual clicks are filtered by the hook's thread-local
 *       dispatch.</li>
 *   <li>S32 in {@code handleConfirmTransaction}: records the server acknowledgement for one action
 *       number.</li>
 *   <li>S30 in {@code handleWindowItems}: records window id and slot count (whole-window resync).</li>
 *   <li>S2F in {@code handleSetSlot}: records window/slot id and stack count (cursor resync uses
 *       windowId -1 / slot -1).</li>
 * </ul>
 * It never cancels, modifies or re-sends a packet, never reads a world, never schedules work and
 * never touches inventories or controllers. All decisions live in the pure
 * {@code ClickReceiptObserver}; listeners only compare packet fields in the callback and never act
 * on the game.
 */
@Mixin(NetHandlerPlayClient.class)
public abstract class MixinWindowClickReceipt {

    @Inject(method = "addToSendQueue", at = @At("HEAD"))
    private void gtnhrts$rtsWindowClickSent(Packet packet, CallbackInfo callback) {
        if (!(packet instanceof C0EPacketClickWindow click)) return;
        WindowReceiptHook.onClickSent(this, click.func_149548_c(), click.func_149544_d(),
                click.func_149543_e(), click.func_149542_h(), click.func_149547_f());
    }

    @Inject(method = "handleConfirmTransaction", at = @At("RETURN"))
    private void gtnhrts$rtsWindowClickConfirmed(S32PacketConfirmTransaction ack, CallbackInfo callback) {
        WindowReceiptHook.onConfirmed(this, ack.func_148889_c(), ack.func_148890_d(), ack.func_148888_e());
    }

    @Inject(method = "handleWindowItems", at = @At("RETURN"))
    private void gtnhrts$rtsWindowItemsApplied(S30PacketWindowItems items, CallbackInfo callback) {
        ItemStack[] stacks = items.func_148910_d();
        WindowReceiptHook.onWindowItems(this, items.func_148911_c(), stacks == null ? 0 : stacks.length);
    }

    @Inject(method = "handleSetSlot", at = @At("RETURN"))
    private void gtnhrts$rtsWindowSetSlotApplied(S2FPacketSetSlot slot, CallbackInfo callback) {
        ItemStack stack = slot.func_149174_e();
        WindowReceiptHook.onSetSlot(this, slot.func_149175_c(), slot.func_149173_d(),
                stack == null ? 0 : stack.stackSize);
    }
}
