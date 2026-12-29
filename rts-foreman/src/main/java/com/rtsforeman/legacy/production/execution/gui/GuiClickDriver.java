package com.rtsforeman.legacy.production.execution.gui;

import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 面向 MC 1.7.10 的按 tick 节拍限流、服务端安全的 GUI windowClick 点击队列驱动器。
 * 防止数据包洪泛刷屏、规避 BogoSorter 拦截干扰、支持同槽连续单件右键突发连点，
 * 并保证在关闭任何 GUI 前将鼠标光标上残留的物品干净地放回背包。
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
     * Batch Fix #45：零 Minecraft 依赖的点击后冷却节拍策略（可直接由无头 JUnit 5 测试验证）。
     *
     * <p>普通可堆叠物品以满速 20 Hz 运行（{@code cooldown = baseCooldownTicks - 1}，即 0 tick 间隔）。
     * 但 IC2 带耐久 / 带电量 / 含动态 NBT 的物品（如 {@code IC2:itemBatLamaCrystal}、
     * {@code IC2:reactorHeatSwitchDiamond}）在客户端渲染槽位时会通过 {@code StackUtil.getOrCreateNbtData}
     * 原地修改客户端的 {@code stackTagCompound}。当通过 {@code C0EPacketClickWindow} 拿起该物品时，
     * 服务端虽然已将其放到服务端光标上，但因检测到 NBT 不一致会锁定容器
     * （{@code setPlayerIsPresent(ep, false)}）并下发 {@code S32(accepted=false) + S30 + S2F}。
     * 在后续放置点击前等待 4 tick，可让客户端回传的 {@code C0F} 先解锁服务端容器，确保放入合成格或机器槽一次成功。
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
     * 将从 {@code srcSlot} 向 {@code dstSlot} 移动 {@code amount} 个物品的确定性点击序列排入队列。
     * 调用方需保证该序列开始执行前鼠标光标为空。
     */
    public void enqueueMoveExact(Container container, Slot srcSlot, Slot dstSlot, int amount) {
        if (srcSlot == null || dstSlot == null || amount <= 0) return;
        ItemStack srcStack = srcSlot.getStack();
        if (srcStack == null || srcStack.stackSize <= 0) return;

        int available = srcStack.stackSize;
        int toMove = Math.min(amount, available);

        if (toMove >= available) {
            // 左键整组拿起并左键放入目标槽位（共 2 次点击）
            enqueueLeftClick(container, srcSlot.slotNumber);
            enqueueLeftClick(container, dstSlot.slotNumber);
            return;
        }

        // 若需移动的数量超过半组：左键整组拿起，右键/分批将多余的 (available - toMove) 放回源槽，再把剩余部分左键放入目标槽！
        int leave = available - toMove;
        if (leave < toMove) {
            enqueueLeftClick(container, srcSlot.slotNumber);
            for (int i = 0; i < leave; i++) {
                enqueueRightClick(container, srcSlot.slotNumber);
            }
            enqueueLeftClick(container, dstSlot.slotNumber);
            return;
        }

        // 左键整组拿起，在目标槽位右键点击 `toMove` 次（每次放下 1 个），最后将剩余物品左键放回源槽
        enqueueLeftClick(container, srcSlot.slotNumber);
        for (int i = 0; i < toMove; i++) {
            enqueueRightClick(container, dstSlot.slotNumber);
        }
        enqueueLeftClick(container, srcSlot.slotNumber);
    }

    /**
     * NEI 风格的多槽位分组派发：仅从 {@code srcSlot} 拿起一次物品，
     * 向 {@code dstSlots} 中的每个目标槽位各分配 {@code amountPerSlot} 个，最后将剩余部分一次性放回源槽。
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
     * 当冷却归零时执行队列中的 windowClick 操作。
     * 针对同一槽位连续放置单个物品的右键点击会自动聚合成突发连点（每 tick 最多 {@value #MAX_RIGHT_CLICK_BURST} 次），以加速摆格。
     * 若当前 tick 至少执行了一次点击则返回 true。
     */
    public boolean tick(Minecraft mc) {
        if (cooldown > 0) {
            cooldown--;
            return false;
        }
        ClickOp op = queue.pollFirst();
        if (op == null) return false;

        if (mc == null || mc.thePlayer == null || mc.playerController == null
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc)) {
            queue.clear();
            return false;
        }
        Container open = mc.thePlayer.openContainer;
        boolean swapToPlayerInv = (op.windowId == 0
                && open != mc.thePlayer.inventoryContainer
                && (open == null || open.windowId == 0));
        if (!swapToPlayerInv && (open == null || open.windowId != op.windowId)) {
            // 容器已切换或已关闭；丢弃队列中残留的过期点击指令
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
                // 对安全的无 NBT / 无耐久可堆叠普通物品启用类似 NEI 的快速摆格连点；
                // 严禁将带 NBT / 带耐久 / 不可堆叠物品的拾取操作卷入同 tick 突发连点！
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
                // 将同一容器同一槽位上的连续单件右键放置聚合成单 tick 突发连点（类似 MouseTweaks 手感）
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
        // clickCooldownTicks=1 -> 普通可堆叠物品冷却为 0（满速 20Hz），拿起 IC2 / NBT / 不可堆叠物品后强制等待 4 tick！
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
     * 若玩家在 GUI 鼠标光标上仍拿着物品，排入点击指令将其放回玩家背包空槽或可合并槽位。
     * Bug #117：若玩家背包已 100% 塞满（既无可合并槽位也无空槽），在等待 4 tick 后安全点击窗口外（-999）将其丢出，
     * 确保任何机器交互动作都绝不会永久死锁卡死！
     * 若当前鼠标光标本来就为空则返回 true。
     */
    public boolean ensureCursorEmpty(Minecraft mc, Container container) {
        if (mc == null || mc.thePlayer == null) return true;
        ItemStack held = mc.thePlayer.inventory.getItemStack();
        if (held == null) {
            stuckCursorTicks = 0;
            return true;
        }
        if (hasQueuedOps()) return false;

        // 优先查找未满的可合并同种物品玩家槽位，其次再选任意空闲玩家槽位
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
