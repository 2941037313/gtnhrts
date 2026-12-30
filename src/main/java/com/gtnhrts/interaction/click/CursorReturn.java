package com.gtnhrts.interaction.click;

import com.gtnhrts.FailureLog;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.function.BooleanSupplier;

/** An interrupted move owns the cursor until the last placement has a receipt.
 * The step supplies the inventory limit, any legal return slot and its own final accounting. */
public final class CursorReturn {
    private final Object player, world, link;
    private final Container window;
    private final int windowId;
    private final GuiClickDriver clicks = new GuiClickDriver();
    private final Slot origin;
    private final ItemStack originBefore;
    private final BooleanSupplier permitted;
    private final Runnable reconcile;
    private BooleanSupplier balanced;
    private int rereads;
    private int observedLimit;

    /** Only the original bulk slot may exceed the vanilla item limit. */
    public CursorReturn originalCapacity(int observed) {
        observedLimit = observed;
        return this;
    }

    private int room(Slot slot) {
        if (slot != origin || observedLimit <= held.getMaxStackSize()) return GuiClickDriver.room(slot, held);
        var stack = slot.getStack();
        if (!slot.isItemValid(held) || stack != null && !ClickPrediction.sameKind(stack, held)) return 0;
        return Math.max(0, Math.max(observedLimit, slot.getSlotStackLimit()) - (stack == null ? 0 : stack.stackSize));
    }

    /** Wait for inventory and container updates without replaying a placement. */
    public CursorReturn verifyBalance(BooleanSupplier check) {
        balanced = check;
        return this;
    }
    private ItemStack held;
    private int toBag;
    private Slot destination;
    private ItemStack placed;
    private ClickReceipts.Confirmation pending;

    public CursorReturn(Minecraft mc, Container window, int toBag, Slot origin,
                        BooleanSupplier permitted, Runnable reconcile) {
        this.player = mc.thePlayer;
        this.world = mc.theWorld;
        this.link = mc.getNetHandler();
        this.window = window;
        this.windowId = window.windowId;
        this.held = mc.thePlayer.inventory.getItemStack().copy();
        this.toBag = Math.min(held.stackSize, Math.max(0, toBag));
        this.origin = origin;
        this.originBefore = origin == null ? null : ItemStack.copyItemStack(origin.getStack());
        this.permitted = permitted;
        this.reconcile = reconcile;
    }

    public static CursorReturn backpack(Minecraft mc, Container window, BooleanSupplier permitted, Runnable reconcile) {
        return new CursorReturn(mc, window, Integer.MAX_VALUE, null, permitted, reconcile);
    }

    private boolean current(Slot slot) {
        return slot != null && slot.slotNumber >= 0 && slot.slotNumber < window.inventorySlots.size()
                && window.getSlot(slot.slotNumber) == slot;
    }

    private boolean sameWindow(Minecraft mc) {
        if (mc.thePlayer != player || mc.theWorld != world || link == null || mc.getNetHandler() != link
                || window.windowId != windowId || HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return false;
        Container open = mc.thePlayer.openContainer;
        return open == window || window == mc.thePlayer.inventoryContainer && (open == null || open.windowId == 0);
    }

    private static ClickReceipts.Hold changed() {
        return new ClickReceipts.Hold(RtsI18n.zhEn("光标归位时窗口、权限或物品已变化，请核对持物",
                "The window, permissions or stack changed while returning items. Check the cursor."));
    }

    /** Check the entire remainder before moving even one item. A split must never
     * move the chest's surplus into the bag or outside the authorized return slot. */
    private Slot destination() {
        var space = GuiClickDriver.cursorSpace(window, held, 1);
        int keep = Math.min(space.capacity(), toBag);
        int back = held.stackSize - keep;
        if (back > 0 && (!current(origin) || ContainerSlotAdapter.isPlayerInventorySlot(origin)
                || !ClickPrediction.same(originBefore, origin.getStack()) || room(origin) < back)) {
            throw new ClickReceipts.Hold(RtsI18n.zhEn("背包和原槽均无法放下光标物品，请腾出空间后继续",
                    "No room in the backpack or original slot. Free space before resuming."));
        }
        if (keep > 0 && !current(space.first())) throw changed();
        return keep == 0 ? origin : space.first();
    }

    public boolean tick(Minecraft mc) {
        if (!sameWindow(mc) || !permitted.getAsBoolean()) throw changed();
        if (ClickReceipts.live().unsettled()) return false;
        if (pending != null) {
            if (!pending.settled() || !current(destination)) throw changed();
            var live = destination.getStack();
            if (!ClickPrediction.same(placed, live)) {
                if (balanced != null && (live == null || ClickPrediction.sameKind(placed, live))
                        && ++rereads <= 3) return false;
                throw changed();
            }
            pending = null;
        }
        if (!ClickPrediction.same(held, mc.thePlayer.inventory.getItemStack())) throw changed();
        if (held == null) {
            if (balanced != null && !balanced.getAsBoolean()) {
                if (++rereads <= 3) return false;
                throw changed();
            }
            reconcile.run();
            FailureLog.event("光标已归位并核对原工序");
            return true;
        }
        if (held.stackSize <= 0 || held.stackSize > held.getMaxStackSize()) throw changed();
        if (!clicks.isIdle()) {
            clicks.tick(mc);
            return false;
        }
        destination = destination();
        int amount = Math.min(held.stackSize, room(destination));
        if (amount <= 0) throw changed();
        // Left-click fills the destination. Use a single right-click only if it would overdraw the order.
        if (destination != origin && amount > toBag) {
            clicks.enqueueRightClick(window, destination.slotNumber);
            amount = 1;
        } else clicks.enqueueLeftClick(window, destination.slotNumber);
        placed = held.copy();
        placed.stackSize = amount + (destination.getHasStack() ? destination.getStack().stackSize : 0);
        if (destination != origin) toBag -= amount;
        held.stackSize -= amount;
        if (held.stackSize == 0) held = null;
        if (!clicks.tick(mc) || (pending = ClickReceipts.live().confirmation(window)) == null) throw changed();
        return false;
    }
}
