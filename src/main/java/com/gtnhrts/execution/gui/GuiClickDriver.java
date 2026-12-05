package com.gtnhrts.execution.gui;

import com.gtnhrts.RtsConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Tick-paced, server-safe GUI windowClick queue for MC 1.7.10.
 * Prevents packet flooding, avoids BogoSorter interference, bursts consecutive single-item right-clicks,
 * and guarantees cursor items are returned cleanly before closing GUIs.
 */
public final class GuiClickDriver {
    public static final int MODE_PICKUP = 0;
    public static final int MODE_SHIFT_CLICK = 1;
    public static final int MODE_HOTBAR_SWAP = 2;
    private static final int MAX_RIGHT_CLICK_BURST = 4;
    private static final int MAX_FAST_CRAFT_BURST = 24;

    private static boolean bogoChecked;
    private static Field bogoCanTakeField;

    private static Boolean setBogoCanTakeStack(boolean value) {
        if (!bogoChecked) {
            bogoChecked = true;
            try {
                bogoCanTakeField = Class.forName("com.cleanroommc.bogosorter.ShortcutHandler")
                        .getField("SetCanTakeStack");
            } catch (Throwable ignored) {
                bogoCanTakeField = null;
            }
        }
        if (bogoCanTakeField == null) return null;
        try {
            boolean prev = bogoCanTakeField.getBoolean(null);
            if (prev != value) bogoCanTakeField.setBoolean(null, value);
            return prev;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class ClickOp {
        final int windowId;
        final int slotNumber;
        final int mouseButton;
        final int mode;

        ClickOp(int windowId, int slotNumber, int mouseButton, int mode) {
            this.windowId = windowId;
            this.slotNumber = slotNumber;
            this.mouseButton = mouseButton;
            this.mode = mode;
        }
    }

    private final Deque<ClickOp> queue = new ArrayDeque<>();
    private int cooldown;
    private int stuckCursorTicks;
    private boolean fastBurstEnabled;

    public void setFastBurstEnabled(boolean fastBurstEnabled) {
        this.fastBurstEnabled = fastBurstEnabled;
    }

    public boolean isIdle() {
        return queue.isEmpty() && cooldown <= 0;
    }

    public boolean hasQueuedOps() {
        return !queue.isEmpty();
    }

    public void clear() {
        queue.clear();
        cooldown = 0;
        stuckCursorTicks = 0;
    }

    public void setCooldown(int ticks) {
        if (ticks > cooldown) {
            cooldown = ticks;
        }
    }

    /**
     * Batch Fix #45: Pure Minecraft-free pacing policy for post-click cooldowns (directly testable in headless JUnit 5).
     *
     * <p>Normal stackable items run at full 20 Hz ({@code cooldown = baseCooldownTicks - 1}, i.e. 0 ticks).
     * However, IC2 damageable / electric / NBT items (e.g. {@code IC2:itemBatLamaCrystal},
     * {@code IC2:reactorHeatSwitchDiamond}) mutate client-side {@code stackTagCompound} during slot rendering
     * via {@code StackUtil.getOrCreateNbtData}. When picked up via {@code C0EPacketClickWindow}, the server
     * executes the pickup onto the server cursor, detects the NBT mismatch, locks the container
     * ({@code setPlayerIsPresent(ep, false)}), and sends {@code S32(accepted=false) + S30 + S2F}.
     * Waiting 4 ticks before the follow-up placement click lets the client's {@code C0F} unlock the server
     * container so the placement click into the crafting grid / machine slot always succeeds on the first try.
     */
    public static final class CooldownPolicy {
        private CooldownPolicy() {}

        public static boolean isSensitiveItem(boolean isDamageable, boolean hasTagCompound, int maxStackSize) {
            return isDamageable || hasTagCompound || maxStackSize <= 1;
        }

        public static boolean canContinueFastBurst(boolean fastBurstEnabled,
                                                   boolean firstOpTouchedSensitive,
                                                   boolean cursorCurrentlySensitive,
                                                   int currentBurstCount,
                                                   int maxBurst,
                                                   boolean sameWindow,
                                                   int nextMode,
                                                   int nextSlotNumber,
                                                   boolean nextTargetHasStack,
                                                   boolean nextTargetIsSensitive) {
            if (!fastBurstEnabled || firstOpTouchedSensitive || cursorCurrentlySensitive) {
                return false;
            }
            if (currentBurstCount >= maxBurst || !sameWindow || nextSlotNumber < 0) {
                return false;
            }
            if (nextMode != MODE_PICKUP) {
                return false;
            }
            if (nextTargetHasStack && nextTargetIsSensitive) {
                return false;
            }
            return true;
        }

        public static int computePostClickCooldown(int baseCooldownTicks, boolean hasRemainingOps,
                                                   boolean isPickupFromNonEmptySlot,
                                                   boolean isNbtOrDamageableOrUnstackable) {
            int base = Math.max(0, baseCooldownTicks - 1);
            if (hasRemainingOps && isPickupFromNonEmptySlot && isNbtOrDamageableOrUnstackable) {
                return Math.max(base, 4);
            }
            return base;
        }
    }

    public void enqueueLeftClick(Container container, int slotNumber) {
        queue.addLast(new ClickOp(container.windowId, slotNumber, 0, MODE_PICKUP));
    }

    public void enqueueRightClick(Container container, int slotNumber) {
        queue.addLast(new ClickOp(container.windowId, slotNumber, 1, MODE_PICKUP));
    }

    public void enqueueShiftClick(Container container, int slotNumber) {
        queue.addLast(new ClickOp(container.windowId, slotNumber, 0, MODE_SHIFT_CLICK));
    }

    /**
     * Queues a deterministic click sequence to move {@code amount} items from {@code srcSlot} to {@code dstSlot}.
     * Caller guarantees cursor is empty before this sequence runs.
     */
    public void enqueueMoveExact(Container container, Slot srcSlot, Slot dstSlot, int amount) {
        if (srcSlot == null || dstSlot == null || amount <= 0) return;
        ItemStack srcStack = srcSlot.getStack();
        if (srcStack == null || srcStack.stackSize <= 0) return;

        int available = srcStack.stackSize;
        int toMove = Math.min(amount, available);

        if (toMove >= available) {
            // Pick up full stack and place into destination (2 clicks)
            enqueueLeftClick(container, srcSlot.slotNumber);
            enqueueLeftClick(container, dstSlot.slotNumber);
            return;
        }

        // If moving more than half of the stack, pick up full stack, return (available - toMove) to src, drop rest in dst!
        int leave = available - toMove;
        if (leave < toMove) {
            enqueueLeftClick(container, srcSlot.slotNumber);
            for (int i = 0; i < leave; i++) {
                enqueueRightClick(container, srcSlot.slotNumber);
            }
            enqueueLeftClick(container, dstSlot.slotNumber);
            return;
        }

        // Pick up full stack, right-click destination `toMove` times (1 item each), return rest to source
        enqueueLeftClick(container, srcSlot.slotNumber);
        for (int i = 0; i < toMove; i++) {
            enqueueRightClick(container, dstSlot.slotNumber);
        }
        enqueueLeftClick(container, srcSlot.slotNumber);
    }

    /**
     * NEI-style grouped multi-slot distribution: picks up {@code srcSlot} ONCE, distributes
     * {@code amountPerSlot} items into every slot in {@code dstSlots}, and returns any remainder ONCE.
     */
    public int enqueueMultiSlotDistribute(Container container, Slot srcSlot, java.util.List<Slot> dstSlots, int amountPerSlot) {
        if (srcSlot == null || dstSlots == null || dstSlots.isEmpty() || amountPerSlot <= 0) return 0;
        ItemStack srcStack = srcSlot.getStack();
        if (srcStack == null || srcStack.stackSize <= 0) return 0;

        int available = srcStack.stackSize;
        int slotsFillable = Math.min(dstSlots.size(), available / amountPerSlot);
        if (slotsFillable <= 0) return 0;

        int totalToPlace = slotsFillable * amountPerSlot;
        enqueueLeftClick(container, srcSlot.slotNumber);
        int cursorRem = available;
        for (int s = 0; s < slotsFillable; s++) {
            Slot dst = dstSlots.get(s);
            if (cursorRem == amountPerSlot) {
                enqueueLeftClick(container, dst.slotNumber);
                cursorRem = 0;
            } else {
                for (int k = 0; k < amountPerSlot; k++) {
                    enqueueRightClick(container, dst.slotNumber);
                }
                cursorRem -= amountPerSlot;
            }
        }
        if (cursorRem > 0) {
            enqueueLeftClick(container, srcSlot.slotNumber);
        }
        return totalToPlace;
    }

    /**
     * Executes queued windowClicks when cooldown expires.
     * Consecutive right-click placements (e.g. dropping N single items into the same slot) are bursted
     * up to {@value #MAX_RIGHT_CLICK_BURST} per tick for snappy transfers.
     * Returns true if at least one click was executed this tick.
     */
    public boolean tick(Minecraft mc) {
        if (cooldown > 0) {
            cooldown--;
            return false;
        }
        ClickOp op = queue.pollFirst();
        if (op == null) return false;

        if (mc == null || mc.thePlayer == null || mc.playerController == null) {
            queue.clear();
            return false;
        }
        Container open = mc.thePlayer.openContainer;
        boolean swapToPlayerInv = (op.windowId == 0
                && open != mc.thePlayer.inventoryContainer
                && (open == null || open.windowId == 0));
        if (!swapToPlayerInv && (open == null || open.windowId != op.windowId)) {
            // Container changed or closed; drop remaining stale clicks
            queue.clear();
            return false;
        }
        Container activeContainer = swapToPlayerInv ? mc.thePlayer.inventoryContainer : open;
        ItemStack cursorBefore = mc.thePlayer.inventory.getItemStack();
        boolean cursorBeforeSensitive = isSensitiveStack(cursorBefore);
        ItemStack beforeTarget = (op.mode == MODE_PICKUP) ? getSlotStack(activeContainer, op.slotNumber) : null;
        boolean isPickupFromNonEmptySlot = false;
        boolean isNbtOrDamageableOrUnstackable = false;
        if (op.mode == MODE_PICKUP && beforeTarget != null && beforeTarget.getItem() != null) {
            boolean targetSens = isSensitiveStack(beforeTarget);
            if (cursorBefore == null || targetSens) {
                isPickupFromNonEmptySlot = true;
                isNbtOrDamageableOrUnstackable = targetSens;
            }
        }
        boolean firstOpTouchedSensitive = isNbtOrDamageableOrUnstackable
                || cursorBeforeSensitive
                || isSensitiveStack(getSlotStack(activeContainer, op.slotNumber));
        Boolean prevBogo = setBogoCanTakeStack(true);
        if (swapToPlayerInv) {
            mc.thePlayer.openContainer = mc.thePlayer.inventoryContainer;
        }
        try {
            mc.playerController.windowClick(op.windowId, op.slotNumber, op.mouseButton, op.mode, mc.thePlayer);
            if (fastBurstEnabled && !firstOpTouchedSensitive) {
                // Fast NEI-like grid fill burst for safe non-NBT/non-damageable stackable items;
                // NEVER burst into or across an NBT/damageable/unstackable pickup!
                int burst = 1;
                while (burst < MAX_FAST_CRAFT_BURST) {
                    ClickOp next = queue.peekFirst();
                    if (next == null) {
                        break;
                    }
                    ItemStack curCursor = mc.thePlayer.inventory.getItemStack();
                    boolean curSensitive = isSensitiveStack(curCursor);
                    ItemStack nextTarget = getSlotStack(activeContainer, next.slotNumber);
                    boolean nextHasStack = nextTarget != null && nextTarget.getItem() != null;
                    boolean nextSensitive = nextHasStack && isSensitiveStack(nextTarget);
                    if (!CooldownPolicy.canContinueFastBurst(
                            fastBurstEnabled, firstOpTouchedSensitive, curSensitive,
                            burst, MAX_FAST_CRAFT_BURST,
                            next.windowId == op.windowId, next.mode, next.slotNumber,
                            nextHasStack, nextSensitive)) {
                        break;
                    }
                    queue.pollFirst();
                    mc.playerController.windowClick(next.windowId, next.slotNumber, next.mouseButton, next.mode, mc.thePlayer);
                    burst++;
                }
            } else if (!firstOpTouchedSensitive && op.mode == MODE_PICKUP && op.mouseButton == 1) {
                // Burst consecutive single-item right-clicks on the same slot/container (like MouseTweaks)
                int burst = 1;
                while (burst < MAX_RIGHT_CLICK_BURST) {
                    ClickOp next = queue.peekFirst();
                    if (next == null || next.windowId != op.windowId
                            || next.mode != MODE_PICKUP || next.mouseButton != 1
                            || next.slotNumber != op.slotNumber) {
                        break;
                    }
                    queue.pollFirst();
                    mc.playerController.windowClick(next.windowId, next.slotNumber, next.mouseButton, next.mode, mc.thePlayer);
                    burst++;
                }
            }
        } finally {
            if (swapToPlayerInv) {
                mc.thePlayer.openContainer = open;
            }
            if (prevBogo != null && !prevBogo) {
                setBogoCanTakeStack(false);
            }
        }
        // clickCooldownTicks=1 -> cooldown=0 for normal stackables (20Hz), 4 ticks after IC2/NBT/unstackable pickup!
        cooldown = CooldownPolicy.computePostClickCooldown(
                RtsConfig.clickCooldownTicks,
                !queue.isEmpty(),
                isPickupFromNonEmptySlot,
                isNbtOrDamageableOrUnstackable);
        return true;
    }

    private static ItemStack getSlotStack(Container container, int slotNumber) {
        if (container == null || container.inventorySlots == null
                || slotNumber < 0 || slotNumber >= container.inventorySlots.size()) {
            return null;
        }
        Object slotObj = container.inventorySlots.get(slotNumber);
        return (slotObj instanceof Slot) ? ((Slot) slotObj).getStack() : null;
    }

    private static boolean isSensitiveStack(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        return CooldownPolicy.isSensitiveItem(
                stack.isItemStackDamageable(),
                stack.hasTagCompound(),
                stack.getMaxStackSize());
    }

    /**
     * If the player is still holding an item on the GUI cursor, queues placing it into an empty player slot.
     * Bug #117: If the player's inventory is 100% full (no mergeable or empty slot), safely drops the cursor item
     * outside the GUI (-999) after 4 ticks so no machine action can ever freeze permanently!
     * Returns true if the cursor is already empty.
     */
    public boolean ensureCursorEmpty(Minecraft mc, Container container) {
        if (mc == null || mc.thePlayer == null) return true;
        ItemStack held = mc.thePlayer.inventory.getItemStack();
        if (held == null) {
            stuckCursorTicks = 0;
            return true;
        }
        if (hasQueuedOps()) return false;

        // First look for a partially filled compatible player slot, then any empty player slot
        Slot emptySlot = null;
        for (Object obj : container.inventorySlots) {
            if (!(obj instanceof Slot)) continue;
            Slot s = (Slot) obj;
            if (!ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
            if (!s.isItemValid(held)) continue;
            ItemStack st = s.getStack();
            if (st == null) {
                if (emptySlot == null) emptySlot = s;
            } else if (st.isItemEqual(held) && ItemStack.areItemStackTagsEqual(st, held)
                    && st.stackSize < st.getMaxStackSize()) {
                stuckCursorTicks = 0;
                enqueueLeftClick(container, s.slotNumber);
                return false;
            }
        }
        if (emptySlot != null) {
            stuckCursorTicks = 0;
            enqueueLeftClick(container, emptySlot.slotNumber);
        } else {
            stuckCursorTicks++;
            if (stuckCursorTicks >= 4) {
                stuckCursorTicks = 0;
                enqueueLeftClick(container, -999);
            }
        }
        return false;
    }
}
