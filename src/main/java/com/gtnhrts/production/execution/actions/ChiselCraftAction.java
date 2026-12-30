package com.gtnhrts.production.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.ChiselRecipeBridge;
import com.gtnhrts.production.execution.GtnhToolMatchLogic;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.GtMachineInspector;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * GTNH 凿子 Chisel 2 雕刻配方（{@link com.gtnhrts.production.recipe.RecipeStep.Kind#CHISEL}）的 100% 合法生存执行步骤。
 *
 * <p>在快捷栏手持玩家的凿子工具，右键打开 {@code ContainerChisel}，通过 {@link GuiClickDriver}
 * 将原方块整组放入输入槽 {@code SlotChiselInput}，利用 {@link ScrollPolicy} 滚动行偏移，
 * 点击匹配的变体槽 {@code SlotChiselSelection}（单击即可转换整组方块），将雕好的方块放回背包并干净地关闭 GUI。</p>
 */
public final class ChiselCraftAction implements IExecutionStep {

    /**
     * 可无头测试的纯 Java Chisel 2 行滚动计算器。
     * Chisel 2 界面展示 {@value #VISIBLE_ROWS} 行 x {@value #COLUMNS} 列（共 60 个可见槽位），
     * 且 {@code MessageScrollUpdate} 按<b>行号</b>而非槽位索引进行寻址。
     */
    public static final class ScrollPolicy {
        public static final int COLUMNS = 10;
        public static final int VISIBLE_ROWS = 6;

        private ScrollPolicy() {}

        public static int computeMaxRowScroll(int activeVariations) {
            if (activeVariations <= 0) return 0;
            return Math.max(0, (activeVariations + COLUMNS - 1) / COLUMNS - VISIBLE_ROWS);
        }

        public static int computeNextRowScroll(int currentRowScroll, int maxRowScroll) {
            if (maxRowScroll <= 0 || currentRowScroll >= maxRowScroll) {
                return -1;
            }
            return Math.min(maxRowScroll, Math.max(0, currentRowScroll) + VISIBLE_ROWS);
        }
    }

    private static volatile boolean chiselNetReflectInit;
    private static Object cachedPacketHandler;
    private static Constructor<?> cachedScrollMsgCtor;
    private static Method cachedSendToServer;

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
    private final GuiClickDriver clicker = new GuiClickDriver();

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
                if (HeadlessContainerHelper.shouldYieldContainerActions(mc)) return Status.RUNNING;
                if (openRetries > 0 && isChiselContainerOpen(mc)) {
                    ticksInPhase = 0;
                    phase = Phase.PUT_INPUT;
                    return Status.RUNNING;
                }
                if (swapWaitTicks > 0) {
                    swapWaitTicks--;
                    return Status.RUNNING;
                }
                if (HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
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
                    HeadlessContainerHelper.swapMainInventoryToHotbar(mc, chiselInvIdx, targetHotbar);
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
                HeadlessContainerHelper.markAutoContainerOpenRequested();
                mc.playerController.sendUseItem(mc.thePlayer, mc.theWorld, held);
                ticksInPhase = 0;
                phase = Phase.WAIT_GUI;
                return Status.RUNNING;
            }

            case WAIT_GUI: {
                ticksInPhase++;
                if (isChiselContainerOpen(mc)) {
                    ticksInPhase = 0;
                    openRetries = 0;
                    phase = Phase.PUT_INPUT;
                    return Status.RUNNING;
                }
                if (ticksInPhase > 35 + openRetries * 15) {
                    if (++openRetries <= 2) {
                        ticksInPhase = 0;
                        phase = Phase.PREPARE_HAND;
                        return Status.RUNNING;
                    }
                    HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
                    failureReason = RtsI18n.zhEn("已尝试打开凿子三次，仍未收到雕刻窗口，尚未放入材料",
                            "No carving window after three attempts. No input was placed.");
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case PUT_INPUT: {
                if (!isChiselContainerOpen(mc)) {
                    clicker.clear();
                    phase = Phase.PREPARE_HAND;
                    return Status.RUNNING;
                }
                Container c = mc.thePlayer.openContainer;
                if (!clicker.isIdle()) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                int craftedSoFar = countInPlayerInventory(mc, targetKey) - initialTargetCount;
                int remaining = stage.expectedOutputCount - craftedSoFar;
                if (remaining <= 0) {
                    phase = Phase.CLOSE_AND_FINISH;
                    return Status.RUNNING;
                }
                if (mc.thePlayer.inventory.getItemStack() != null) {
                    phase = Phase.DROP_CURSOR;
                    return Status.RUNNING;
                }

                int inputSlotIdx = findChiselInputSlot(c);
                if (inputSlotIdx < 0) {
                    failureReason = "SlotChiselInput not found in ContainerChisel";
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.FAILED;
                }
                Slot inSlot = (Slot) c.inventorySlots.get(inputSlotIdx);
                if (inSlot.getHasStack()) {
                    if (ItemKeyAdapter.stackMatches(inSlot.getStack(), inputKey)) {
                        ticksInPhase = 0;
                        phase = Phase.WAIT_VARIATIONS;
                        return Status.RUNNING;
                    }
                    // 通过 GuiClickDriver 将凿子输入槽内残留的无关方块退回玩家背包
                    clicker.enqueueShiftClick(c, inputSlotIdx);
                    clicker.tick(mc);
                    return Status.RUNNING;
                }

                int srcSlotIdx = findSourceItemInContainer(c, mc, inputKey, remaining);
                if (srcSlotIdx < 0) {
                    failureReason = "Missing input " + inputKey.displayName + " in inventory for Chisel";
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.FAILED;
                }
                Slot srcSlot = (Slot) c.inventorySlots.get(srcSlotIdx);
                ItemStack srcStack = srcSlot.getStack();
                int want = Math.min(remaining, Math.min(srcStack.stackSize, srcStack.getMaxStackSize()));

                // 拆分堆叠前校验空闲槽位：若拆分后源槽位仍被占用（srcStack.stackSize > want），
                // 必须在拆分前确认玩家背包中留有空槽或可合并槽位来容纳雕刻产物！
                if (srcStack.stackSize > want && !hasRoomForCarvedOutput(c, mc, targetKey, want)) {
                    failureReason = "No free inventory slot to split and store chiseled " + targetKey.displayName;
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.FAILED;
                }

                clicker.enqueueMoveExact(c, srcSlot, inSlot, want);
                clicker.tick(mc);
                ticksInPhase = 0;
                phase = Phase.WAIT_VARIATIONS;
                return Status.RUNNING;
            }

            case WAIT_VARIATIONS: {
                if (!isChiselContainerOpen(mc)) {
                    clicker.clear();
                    phase = Phase.PREPARE_HAND;
                    return Status.RUNNING;
                }
                if (!clicker.isIdle()) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                Container c = mc.thePlayer.openContainer;
                if (mc.thePlayer.inventory.getItemStack() != null) {
                    if (!clicker.ensureCursorEmpty(mc, c)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                }
                ticksInPhase++;
                if (ticksInPhase == 1) {
                    currentScrollOffset = 0;
                    syncChiselScroll(c, 0);
                }
                if (ticksInPhase >= 3) {
                    ticksInPhase = 0;
                    phase = Phase.PICK_VARIATION;
                }
                return Status.RUNNING;
            }

            case PICK_VARIATION: {
                if (!isChiselContainerOpen(mc)) {
                    clicker.clear();
                    phase = Phase.PREPARE_HAND;
                    return Status.RUNNING;
                }
                Container c = mc.thePlayer.openContainer;
                if (!clicker.isIdle()) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                int selIdx = findMatchingVariationSlot(c, targetKey);
                if (selIdx >= 0) {
                    // 普通左键点击 SlotChiselSelection 会把 SlotChiselInput 内的整组方块一次性转换到鼠标光标上！
                    clicker.enqueueLeftClick(c, selIdx);
                    clicker.tick(mc);
                    ticksInPhase = 0;
                    phase = Phase.DROP_CURSOR;
                    return Status.RUNNING;
                }
                ticksInPhase++;
                if (ticksInPhase == 3) {
                    int maxRowScroll = readChiselMaxRowScroll(c);
                    int nextRowScroll = ScrollPolicy.computeNextRowScroll(currentScrollOffset, maxRowScroll);
                    if (nextRowScroll >= 0) {
                        currentScrollOffset = nextRowScroll;
                        syncChiselScroll(c, currentScrollOffset);
                        ticksInPhase = 0;
                        return Status.RUNNING;
                    }
                }
                if (ticksInPhase > 20) {
                    failureReason = "Target variation " + targetKey.displayName + " not visible in Chisel GUI (rowScroll "
                            + currentScrollOffset + "/" + readChiselMaxRowScroll(c) + ")";
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case DROP_CURSOR: {
                if (!isChiselContainerOpen(mc)) {
                    clicker.clear();
                    if (countInPlayerInventory(mc, targetKey) - initialTargetCount >= stage.expectedOutputCount) {
                        return Status.DONE;
                    }
                    phase = Phase.PREPARE_HAND;
                    return Status.RUNNING;
                }
                Container c = mc.thePlayer.openContainer;
                if (!clicker.isIdle()) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                ticksInPhase++;
                ItemStack cursor = mc.thePlayer.inventory.getItemStack();
                if (cursor != null) {
                    int destSlot = findDropPlayerSlot(c, mc, cursor);
                    if (destSlot < 0) {
                        failureReason = "No free inventory slot to store chiseled " + targetKey.displayName;
                        HeadlessContainerHelper.closeServerContainerSafely(mc);
                        return Status.FAILED;
                    }
                    clicker.enqueueLeftClick(c, destSlot);
                    clicker.tick(mc);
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
                if (HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    Container open = mc.thePlayer.openContainer;
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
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
        clicker.clear();
        if (phase == Phase.WAIT_GUI || phase == Phase.PREPARE_HAND) {
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        }
        if (mc != null && mc.thePlayer != null) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
    }

    @Override
    public String getStatusText() {
        return RtsI18n.zhEn("凿子加工: ", "Chisel carving: ")
                + (targetKey != null ? targetKey.displayName : "?") + " [" + phase + "]";
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    private static boolean isChiselContainerOpen(Minecraft mc) {
        return mc != null && mc.thePlayer != null
                && mc.thePlayer.openContainer != null
                && mc.thePlayer.openContainer.windowId != 0
                && mc.thePlayer.openContainer.getClass().getName().endsWith("ContainerChisel");
    }

    private static void ensureChiselNetReflect() {
        if (chiselNetReflectInit) return;
        chiselNetReflectInit = true;
        try {
            Class<?> phCls = Class.forName("team.chisel.network.PacketHandler");
            cachedPacketHandler = phCls.getField("INSTANCE").get(null);
            Class<?> msgCls = Class.forName("team.chisel.network.message.MessageScrollUpdate");
            cachedScrollMsgCtor = msgCls.getConstructor(int.class);
            if (cachedPacketHandler != null) {
                cachedSendToServer = GtMachineInspector.ReflectionCache.findMethod(
                        cachedPacketHandler.getClass(), "sendToServer",
                        cpw.mods.fml.common.network.simpleimpl.IMessage.class);
            }
        } catch (Throwable ignored) {}
    }

    private static Object getChiselSelectionInventory(Container c) {
        if (c == null) return null;
        Field invField = GtMachineInspector.ReflectionCache.findField(c.getClass(), "inventory");
        if (invField == null) return null;
        try {
            return invField.get(c);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int readChiselMaxRowScroll(Container c) {
        Object selInv = getChiselSelectionInventory(c);
        if (selInv != null) {
            Field fActive = GtMachineInspector.ReflectionCache.findField(selInv.getClass(), "activeVariations");
            if (fActive != null) {
                try {
                    int activeVars = fActive.getInt(selInv);
                    return ScrollPolicy.computeMaxRowScroll(activeVars);
                } catch (Throwable ignored) {}
            }
            Method mGetActive = GtMachineInspector.ReflectionCache.findMethod(selInv.getClass(), "getActiveVariations");
            if (mGetActive != null) {
                try {
                    Object v = mGetActive.invoke(selInv);
                    if (v instanceof Number) {
                        return ScrollPolicy.computeMaxRowScroll(((Number) v).intValue());
                    }
                } catch (Throwable ignored) {}
            }
            Method mGetMax = GtMachineInspector.ReflectionCache.findMethod(selInv.getClass(), "getMaxScroll");
            if (mGetMax != null) {
                try {
                    Object v = mGetMax.invoke(selInv);
                    if (v instanceof Number) {
                        return Math.max(0, ((Number) v).intValue());
                    }
                } catch (Throwable ignored) {}
            }
        }
        return ScrollPolicy.computeMaxRowScroll(120);
    }

    private static void syncChiselScroll(Container c, int rowScrollOffset) {
        if (c == null) return;
        try {
            Object selInv = getChiselSelectionInventory(c);
            if (selInv != null) {
                Method mSetScroll = GtMachineInspector.ReflectionCache.findMethod(
                        selInv.getClass(), "setCurrentScroll", int.class);
                Method mUpdateItems = GtMachineInspector.ReflectionCache.findMethod(
                        selInv.getClass(), "updateItems");
                if (mSetScroll != null) {
                    mSetScroll.invoke(selInv, rowScrollOffset);
                }
                if (mUpdateItems != null) {
                    mUpdateItems.invoke(selInv);
                }
            }
            ensureChiselNetReflect();
            if (cachedPacketHandler != null && cachedScrollMsgCtor != null && cachedSendToServer != null) {
                Object msg = cachedScrollMsgCtor.newInstance(rowScrollOffset);
                cachedSendToServer.invoke(cachedPacketHandler, msg);
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[ChiselCraft] Failed to sync row scroll {}: {}", rowScrollOffset, t.getMessage());
        }
    }

    private static int findChiselInInventory(Minecraft mc) {
        ItemStack[] main = mc.thePlayer.inventory.mainInventory;
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(main.length);
        for (int i = 0; i < scanLen; i++) {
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

    private static int findSourceItemInContainer(Container c, Minecraft mc, ItemKey key, int remaining) {
        int fallbackIdx = -1;
        for (int i = 0; i < c.inventorySlots.size(); i++) {
            Slot s = (Slot) c.inventorySlots.get(i);
            if (!ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
            if (s.getSlotIndex() == mc.thePlayer.inventory.currentItem) continue;
            if (s.getHasStack() && ItemKeyAdapter.stackMatches(s.getStack(), key)) {
                if (s.getStack().stackSize <= remaining) {
                    return i; // 优先挑选数量 <= remaining 的物品栈，这样整格拿起后能顺便腾出它原本占用的槽位！
                }
                if (fallbackIdx < 0) fallbackIdx = i;
            }
        }
        return fallbackIdx;
    }

    private static boolean hasRoomForCarvedOutput(Container c, Minecraft mc, ItemKey targetKey, int count) {
        for (int i = 0; i < c.inventorySlots.size(); i++) {
            Slot s = (Slot) c.inventorySlots.get(i);
            if (!ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
            if (s.getSlotIndex() == mc.thePlayer.inventory.currentItem) continue;
            ItemStack existing = s.getStack();
            if (existing == null) {
                return true;
            }
            if (ItemKeyAdapter.stackMatches(existing, targetKey)
                    && existing.stackSize + count <= existing.getMaxStackSize()) {
                return true;
            }
        }
        return false;
    }

    private static int findDropPlayerSlot(Container c, Minecraft mc, ItemStack cursor) {
        int emptyIdx = -1;
        for (int i = 0; i < c.inventorySlots.size(); i++) {
            Slot s = (Slot) c.inventorySlots.get(i);
            if (!ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
            // 绝不点击当前手持凿子所在的锁定快捷栏槽位
            if (s.getSlotIndex() == mc.thePlayer.inventory.currentItem) continue;
            if (!s.isItemValid(cursor)) continue;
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
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && ItemKeyAdapter.stackMatches(st, key)) {
                total += st.stackSize;
            }
        }
        return total;
    }
}
