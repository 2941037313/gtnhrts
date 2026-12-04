package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.compat.ChiselRecipeBridge;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.Map;

/**
 * 100% legit Survival execution step for GTNH Chisel 2 carving ({@link com.gtnhrts.recipe.RecipeStep.Kind#CHISEL}).
 *
 * <p>Holds the player's Chisel tool in the hotbar, right-clicks to open {@code ContainerChisel},
 * loads the source block stack into {@code SlotChiselInput}, clicks the matching {@code SlotChiselSelection}
 * variation (converting the whole stack in one click), places the carved stack into player inventory,
 * and closes the GUI cleanly.</p>
 */
public final class ChiselCraftAction implements IExecutionStep {
    private enum Phase {
        PREPARE_HAND,
        WAIT_GUI,
        PUT_INPUT,
        WAIT_VARIATIONS,
        PICK_VARIATION,
        DROP_CURSOR,
        CLOSE_AND_FINISH
    }

    private final ProductionPlan.PlannedStage stage;
    private final ItemKey inputKey;
    private final ItemKey targetKey;

    private Phase phase = Phase.PREPARE_HAND;
    private int initialTargetCount = -1;
    private int ticksInPhase;
    private int swapWaitTicks;
    private int openRetries;
    private int currentScrollOffset;
    private String failureReason = "";

    public ChiselCraftAction(ProductionPlan.PlannedStage stage) {
        this.stage = stage;
        this.targetKey = stage.recipe.primaryOutput;
        ItemKey foundIn = null;
        for (Map.Entry<ItemKey, Integer> e : stage.consumedInputs.entrySet()) {
            if (e.getValue() > 0 && !e.getKey().isFluid()) {
                foundIn = e.getKey();
                break;
            }
        }
        this.inputKey = foundIn;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        if (inputKey == null || targetKey == null) {
            failureReason = "Invalid chisel recipe stage";
            return Status.FAILED;
        }
        if (initialTargetCount < 0) {
            initialTargetCount = countInPlayerInventory(mc, targetKey);
        }

        switch (phase) {
            case PREPARE_HAND: {
                if (swapWaitTicks > 0) {
                    swapWaitTicks--;
                    return Status.RUNNING;
                }
                if (com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    swapWaitTicks = 2;
                    return Status.RUNNING;
                }
                int chiselInvIdx = findChiselInInventory(mc);
                if (chiselInvIdx < 0) {
                    failureReason = "Missing Chisel tool in inventory";
                    return Status.FAILED;
                }
                if (chiselInvIdx >= 9) {
                    int targetHotbar = pickHotbarSlot(mc);
                    // Bug #56: Route through HeadlessContainerHelper mode-0 swap (works reliably in GTNH 2.9.0 ContainerPlayer!)
                    com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, chiselInvIdx, targetHotbar);
                    swapWaitTicks = 3;
                    return Status.RUNNING;
                } else {
                    mc.thePlayer.inventory.currentItem = chiselInvIdx;
                    mc.playerController.updateController();
                }
                ItemStack held = mc.thePlayer.inventory.getCurrentItem();
                if (!ChiselRecipeBridge.isChiselItem(held)) {
                    swapWaitTicks = 2;
                    return Status.RUNNING;
                }
                mc.playerController.sendUseItem(mc.thePlayer, mc.theWorld, held);
                ticksInPhase = 0;
                phase = Phase.WAIT_GUI;
                return Status.RUNNING;
            }

            case WAIT_GUI: {
                ticksInPhase++;
                if (isChiselContainerOpen(mc)) {
                    ticksInPhase = 0;
                    phase = Phase.PUT_INPUT;
                    return Status.RUNNING;
                }
                if (ticksInPhase > 35) {
                    if (++openRetries <= 2) {
                        ticksInPhase = 0;
                        phase = Phase.PREPARE_HAND;
                        return Status.RUNNING;
                    }
                    failureReason = "ContainerChisel GUI did not open";
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case PUT_INPUT: {
                if (!isChiselContainerOpen(mc)) {
                    phase = Phase.PREPARE_HAND;
                    return Status.RUNNING;
                }
                int craftedSoFar = countInPlayerInventory(mc, targetKey) - initialTargetCount;
                int remaining = stage.expectedOutputCount - craftedSoFar;
                if (remaining <= 0) {
                    phase = Phase.CLOSE_AND_FINISH;
                    return Status.RUNNING;
                }

                Container c = mc.thePlayer.openContainer;
                if (mc.thePlayer.inventory.getItemStack() != null) {
                    phase = Phase.DROP_CURSOR;
                    return Status.RUNNING;
                }

                int inputSlotIdx = findChiselInputSlot(c);
                if (inputSlotIdx < 0) {
                    failureReason = "SlotChiselInput not found in ContainerChisel";
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.FAILED;
                }
                Slot inSlot = (Slot) c.inventorySlots.get(inputSlotIdx);
                if (inSlot.getHasStack()) {
                    if (ItemKeyAdapter.stackMatches(inSlot.getStack(), inputKey)) {
                        ticksInPhase = 0;
                        phase = Phase.WAIT_VARIATIONS;
                        return Status.RUNNING;
                    }
                    // Eject unrelated block in chisel input slot back to player inventory
                    mc.playerController.windowClick(c.windowId, inputSlotIdx, 0, 1, mc.thePlayer);
                    return Status.RUNNING;
                }

                int srcSlotIdx = findSourceItemInContainer(c, mc, inputKey);
                if (srcSlotIdx < 0) {
                    failureReason = "Missing input " + inputKey.displayName + " in inventory for Chisel";
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.FAILED;
                }
                Slot srcSlot = (Slot) c.inventorySlots.get(srcSlotIdx);
                ItemStack srcStack = srcSlot.getStack();
                int want = Math.min(remaining, Math.min(srcStack.stackSize, srcStack.getMaxStackSize()));

                if (srcStack.stackSize <= want) {
                    mc.playerController.windowClick(c.windowId, srcSlotIdx, 0, 0, mc.thePlayer);
                    mc.playerController.windowClick(c.windowId, inputSlotIdx, 0, 0, mc.thePlayer);
                } else {
                    mc.playerController.windowClick(c.windowId, srcSlotIdx, 0, 0, mc.thePlayer);
                    for (int i = 0; i < want; i++) {
                        mc.playerController.windowClick(c.windowId, inputSlotIdx, 1, 0, mc.thePlayer);
                    }
                    mc.playerController.windowClick(c.windowId, srcSlotIdx, 0, 0, mc.thePlayer);
                }
                ticksInPhase = 0;
                phase = Phase.WAIT_VARIATIONS;
                return Status.RUNNING;
            }

            case WAIT_VARIATIONS: {
                ticksInPhase++;
                if (!isChiselContainerOpen(mc)) {
                    phase = Phase.PREPARE_HAND;
                    return Status.RUNNING;
                }
                if (ticksInPhase == 1) {
                    currentScrollOffset = 0;
                    syncChiselScroll(mc.thePlayer.openContainer, 0);
                }
                if (ticksInPhase >= 3) {
                    ticksInPhase = 0;
                    phase = Phase.PICK_VARIATION;
                }
                return Status.RUNNING;
            }

            case PICK_VARIATION: {
                if (!isChiselContainerOpen(mc)) {
                    phase = Phase.PREPARE_HAND;
                    return Status.RUNNING;
                }
                Container c = mc.thePlayer.openContainer;
                int selIdx = findMatchingVariationSlot(c, targetKey);
                if (selIdx >= 0) {
                    // Normal left-click on SlotChiselSelection converts the ENTIRE stack in SlotChiselInput onto cursor!
                    mc.playerController.windowClick(c.windowId, selIdx, 0, 0, mc.thePlayer);
                    ticksInPhase = 0;
                    phase = Phase.DROP_CURSOR;
                    return Status.RUNNING;
                }
                ticksInPhase++;
                // Bug #60: GTNH 2.9.0 Chisel groups (like glass) have >60 variations! Scroll through pages via MessageScrollUpdate!
                if (ticksInPhase == 3) {
                    int maxScroll = readChiselMaxScroll(c);
                    if (currentScrollOffset + 50 < maxScroll) {
                        currentScrollOffset += 50;
                        syncChiselScroll(c, currentScrollOffset);
                        ticksInPhase = 0;
                        return Status.RUNNING;
                    }
                }
                if (ticksInPhase > 20) {
                    failureReason = "Target variation " + targetKey.displayName + " not visible in Chisel GUI (scrolled "
                            + currentScrollOffset + "/" + readChiselMaxScroll(c) + ")";
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case DROP_CURSOR: {
                ticksInPhase++;
                if (!isChiselContainerOpen(mc)) {
                    if (countInPlayerInventory(mc, targetKey) - initialTargetCount >= stage.expectedOutputCount) {
                        return Status.DONE;
                    }
                    phase = Phase.PREPARE_HAND;
                    return Status.RUNNING;
                }
                Container c = mc.thePlayer.openContainer;
                ItemStack cursor = mc.thePlayer.inventory.getItemStack();
                if (cursor != null) {
                    int destSlot = findDropPlayerSlot(c, mc, cursor);
                    if (destSlot < 0) {
                        failureReason = "No free inventory slot to store chiseled " + targetKey.displayName;
                        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                        return Status.FAILED;
                    }
                    mc.playerController.windowClick(c.windowId, destSlot, 0, 0, mc.thePlayer);
                    ticksInPhase = 0;
                    return Status.RUNNING;
                }
                if (ticksInPhase >= 2) {
                    int craftedSoFar = countInPlayerInventory(mc, targetKey) - initialTargetCount;
                    if (craftedSoFar >= stage.expectedOutputCount) {
                        phase = Phase.CLOSE_AND_FINISH;
                    } else {
                        phase = Phase.PUT_INPUT;
                    }
                    ticksInPhase = 0;
                }
                return Status.RUNNING;
            }

            case CLOSE_AND_FINISH: {
                if (com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                GtnhRtsMod.LOG.info("[ChiselCraft] Carved {}x {} cleanly.",
                        Math.max(0, countInPlayerInventory(mc, targetKey) - initialTargetCount), targetKey.displayName);
                return Status.DONE;
            }

            default:
                return Status.FAILED;
        }
    }

    @Override
    public void cancel(Minecraft mc) {
        if (mc != null && mc.thePlayer != null && isChiselContainerOpen(mc)) {
            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
    }

    @Override
    public String getStatusText() {
        return "凿子加工: " + (targetKey != null ? targetKey.displayName : "?") + " [" + phase + "]";
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    private static boolean isChiselContainerOpen(Minecraft mc) {
        return mc.thePlayer != null && mc.thePlayer.openContainer != null
                && mc.thePlayer.openContainer.getClass().getName().endsWith("ContainerChisel");
    }

    private static int readChiselMaxScroll(Container c) {
        if (c == null) return 60;
        try {
            Object selInv = c.getClass().getField("inventory").get(c);
            if (selInv != null) {
                Object v = selInv.getClass().getMethod("getMaxScroll").invoke(selInv);
                if (v instanceof Integer) return (Integer) v;
            }
        } catch (Throwable ignored) {}
        return 60;
    }

    private static void syncChiselScroll(Container c, int scrollOffset) {
        if (c == null) return;
        try {
            Object selInv = c.getClass().getField("inventory").get(c);
            if (selInv != null) {
                selInv.getClass().getMethod("setCurrentScroll", int.class).invoke(selInv, scrollOffset);
                selInv.getClass().getMethod("updateItems").invoke(selInv);
            }
            Class<?> phCls = Class.forName("team.chisel.network.PacketHandler");
            Object net = phCls.getField("INSTANCE").get(null);
            Class<?> msgCls = Class.forName("team.chisel.network.message.MessageScrollUpdate");
            Object msg = msgCls.getConstructor(int.class).newInstance(scrollOffset);
            net.getClass().getMethod("sendToServer", cpw.mods.fml.common.network.simpleimpl.IMessage.class)
                    .invoke(net, msg);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[ChiselCraft] Failed to sync scroll {}: {}", scrollOffset, t.getMessage());
        }
    }

    private static int findChiselInInventory(Minecraft mc) {
        ItemStack[] main = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < main.length; i++) {
            if (ChiselRecipeBridge.isChiselItem(main[i])) return i;
        }
        return -1;
    }

    private static int pickHotbarSlot(Minecraft mc) {
        ItemStack[] main = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < 9; i++) {
            if (main[i] == null) return i;
        }
        return 0;
    }

    private static int findPlayerSlotInContainer(Container c, Minecraft mc, int playerInvIdx) {
        for (int i = 0; i < c.inventorySlots.size(); i++) {
            Slot s = (Slot) c.inventorySlots.get(i);
            if (s.inventory == mc.thePlayer.inventory && s.getSlotIndex() == playerInvIdx) {
                return i;
            }
        }
        return -1;
    }

    private static int findChiselInputSlot(Container c) {
        for (int i = 0; i < c.inventorySlots.size(); i++) {
            Slot s = (Slot) c.inventorySlots.get(i);
            if (s.getClass().getName().endsWith("SlotChiselInput")) return i;
        }
        return c.inventorySlots.size() > 60 ? 60 : -1;
    }

    private static int findMatchingVariationSlot(Container c, ItemKey target) {
        for (int i = 0; i < c.inventorySlots.size(); i++) {
            Slot s = (Slot) c.inventorySlots.get(i);
            if (s.getClass().getName().endsWith("SlotChiselSelection")) {
                ItemStack st = s.getStack();
                if (st != null && ItemKeyAdapter.stackMatches(st, target)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int findSourceItemInContainer(Container c, Minecraft mc, ItemKey key) {
        for (int i = 0; i < c.inventorySlots.size(); i++) {
            Slot s = (Slot) c.inventorySlots.get(i);
            if (s.inventory == mc.thePlayer.inventory && s.getHasStack()
                    && ItemKeyAdapter.stackMatches(s.getStack(), key)) {
                return i;
            }
        }
        return -1;
    }

    private static int findDropPlayerSlot(Container c, Minecraft mc, ItemStack cursor) {
        int emptyIdx = -1;
        for (int i = 0; i < c.inventorySlots.size(); i++) {
            Slot s = (Slot) c.inventorySlots.get(i);
            if (s.inventory != mc.thePlayer.inventory) continue;
            // Never click the locked held chisel hotbar slot
            if (s.getSlotIndex() == mc.thePlayer.inventory.currentItem) continue;
            ItemStack existing = s.getStack();
            if (existing == null) {
                if (emptyIdx < 0) emptyIdx = i;
            } else if (existing.isItemEqual(cursor) && ItemStack.areItemStackTagsEqual(existing, cursor)
                    && existing.stackSize + cursor.stackSize <= existing.getMaxStackSize()) {
                return i;
            }
        }
        return emptyIdx;
    }

    private static int countInPlayerInventory(Minecraft mc, ItemKey key) {
        int total = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && ItemKeyAdapter.stackMatches(st, key)) {
                total += st.stackSize;
            }
        }
        return total;
    }
}
