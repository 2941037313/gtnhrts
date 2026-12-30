package com.gtnhrts.interaction.click;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.FailureLog;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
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
    private static final int MODE_DRAG = 5;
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

    private record ExactMove(Slot source, Slot target, ItemStack sample, int requested, boolean ordinary,
                             InputProgress input) {
        boolean retryable() { return input != null; }
    }

    /** Only monotone machine deposits can lose items between acknowledged steps. */
    static final class InputProgress {
        private final int limit;
        private final boolean adaptive;
        private boolean withdrawal;
        private int consumed;
        private int extra;

        int extra() { return extra; }

        InputProgress(int limit) { this(limit, true); }

        InputProgress(int limit, boolean adaptive) {
            this.limit = limit;
            this.adaptive = adaptive;
        }

        boolean accepts(ExactMove move, StackTransferPlan.Step step) {
            ItemStack current = move.target.getStack();
            if (current != null && (current.stackSize <= 0 || !ClickPrediction.sameKind(current, move.sample))) return false;
            if (withdrawal) return matches(current, move.sample, step.target());
            return accepts(step, current == null ? 0 : current.stackSize,
                    Math.min(move.target.getSlotStackLimit(), move.sample.getMaxStackSize()));
        }

        boolean accepts(StackTransferPlan.Step step, int count, int cap) {
            if (cap != limit || count < 0 || count > step.target() - consumed || step.target() > cap) return false;
            extra = 0;
            if (!step.fromSource()) {
                int put = step.button() == 0 ? step.cursor() : 1;
                int planned = Math.min(put, cap - step.target());
                if (step.cursor() <= 0 || planned <= 0) return false;
                extra = Math.min(put, cap - count) - planned;
                if (!adaptive && extra != 0) return false;
            }
            // The next step still describes the original target. A top-off replaces some
            // or all of the items just consumed, reducing the return to the player.
            consumed = step.target() - count - extra;
            return true;
        }
    }

    private static final class ClickOp {
        final Container owner;
        final int windowId;
        final int slotNumber;
        final int mouseButton;
        final int mode;
        ItemStack slotBefore;
        ClickPrediction.MachineOutput output;
        ExactMove move;
        StackTransferPlan.Step step;
        boolean withdraw, storageShift;
        boolean checkSlot;

        ClickOp(Container container, int slotNumber, int mouseButton, int mode) {
            if (slotNumber < 0) throw new IllegalArgumentException("禁止自动点击窗口外部");
            this.owner = container;
            this.windowId = container.windowId;
            this.slotNumber = slotNumber;
            this.mouseButton = mouseButton;
            this.mode = mode;
        }
    }

    private final Deque<ClickOp> queue = new ArrayDeque<>();
    private int cooldown;
    private ItemStack expectedCursor;
    private boolean verifyCursor;
    private int cursorAttempts;
    private boolean fastBurstEnabled;
    private boolean inputDrift;
    private int extraInput;
    private int topUpLimit;

    public boolean inputDrift() { return inputDrift; }
    public int extraInput() { return extraInput; }
    public int topUpLimit() { return topUpLimit; }

    /** Only a verified transfer resets the limit. The original attempt is not a retry. */
    public static final class SplitRetries {
        private int attempts;

        public void retry(String message) {
            if (++attempts > 3) throw new ClickReceipts.Hold(message);
        }

        public void progressed() { attempts = 0; }
    }

    private static boolean liveSlot(Container window, Slot slot) {
        return slot.slotNumber >= 0 && slot.slotNumber < window.inventorySlots.size()
                && window.inventorySlots.get(slot.slotNumber) == slot;
    }

    public void cancelInputForRetry() {
        if (inputDrift) return; // 后续 tick 可能已经排入归位点击。
        queue.clear();
        verifyCursor = false;
        expectedCursor = null;
        inputDrift = true;
    }

    /** Verify a complete landing before moving any part of an interrupted input. */
    public boolean returnInput(Minecraft mc, Container window, Slot source) {
        if (window != mc.thePlayer.openContainer) throw new ClickReceipts.Hold("投料窗口已变化");
        if (!isIdle()) { tick(mc); return false; }
        ItemStack held = mc.thePlayer.inventory.getItemStack();
        if (held == null) return true;
        Slot destination = source != null && source.inventory == mc.thePlayer.inventory
                && source.getSlotIndex() >= 0 && source.getSlotIndex() < 36
                && liveSlot(window, source) && room(source, held) >= held.stackSize
                ? source : cursorDestination(window, held, held.stackSize);
        if (destination == null || ++cursorAttempts > 3)
            throw new ClickReceipts.Hold("投料光标无法安全归位，请腾出背包空间并核对持物");
        expectedCursor = held.copy();
        verifyCursor = true;
        enqueueLeftClick(window, destination.slotNumber);
        tick(mc);
        return false;
    }

    public void setFastBurstEnabled(boolean fastBurstEnabled) {
        this.fastBurstEnabled = fastBurstEnabled;
    }

    public boolean isIdle() {
        return queue.isEmpty() && cooldown <= 0;
    }

    public boolean isCoolingDown() {
        return cooldown > 0;
    }

    public boolean hasQueuedOps() {
        return !queue.isEmpty();
    }

    public void clear() {
        queue.clear();
        cooldown = 0;
        expectedCursor = null;
        verifyCursor = false;
        cursorAttempts = 0;
        inputDrift = false;
        extraInput = topUpLimit = 0;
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
            if (nextMode != MODE_PICKUP && nextMode != MODE_DRAG) {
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

    private void enqueue(ClickOp op) {
        // Only the first slot has a known pre-state. The rest of a split relies on the
        // preceding cursor and transaction replies, never on a stale pre-split stack.
        if (queue.isEmpty()) {
            op.checkSlot = true;
            op.slotBefore = ItemStack.copyItemStack(getSlotStack(op.owner, op.slotNumber));
        }
        queue.addLast(op);
    }

    public void enqueueLeftClick(Container container, int slotNumber) {
        enqueue(new ClickOp(container, slotNumber, 0, MODE_PICKUP));
    }

    public void enqueueRightClick(Container container, int slotNumber) {
        enqueue(new ClickOp(container, slotNumber, 1, MODE_PICKUP));
    }

    public void enqueueShiftClick(Container container, int slotNumber) {
        enqueue(new ClickOp(container, slotNumber, 0, MODE_SHIFT_CLICK));
    }

    /** 只供有两端实收核对的实体仓储使用。 */
    public void enqueueStorageShift(Container container, int slotNumber) {
        var op = new ClickOp(container, slotNumber, 0, MODE_SHIFT_CLICK);
        op.storageShift = true;
        enqueue(op);
    }

    public void enqueueOutputPickup(Container container, int slotNumber, ClickPrediction.MachineOutput output) {
        var op = new ClickOp(container, slotNumber, 0, MODE_SHIFT_CLICK);
        op.output = output;
        enqueue(op);
    }

    @FunctionalInterface
    public interface OverlayClick {
        void send(int slot, int button, int mode);
    }

    /** NEI owns the transaction while its overlay is running. Only replay a plain matrix distribution. */
    public void sendMatrixOverlay(Container window, OverlayClick sender) {
        if (queue.isEmpty() || queue.stream().anyMatch(op -> op.owner != window || op.windowId != window.windowId
                || op.move != null || op.output != null || (op.mode != MODE_PICKUP && op.mode != MODE_DRAG)))
            throw new ClickReceipts.Hold("NEI 填格前窗口已改变");
        while (!queue.isEmpty()) {
            var op = queue.removeFirst();
            sender.send(op.slotNumber, op.mouseButton, op.mode);
        }
        clear();
    }

    /** Only the pickup is known in advance. Bulk storage can display thousands of items
     * and deliver just one stack (or less) per click. Never click the source with an
     * empty cursor to "return" the difference between its counter and the request. */
    public void enqueueMoveExact(Container container, Slot srcSlot, Slot dstSlot, int amount) {
        enqueueMoveExact(container, srcSlot, dstSlot, amount, false);
    }

    private void enqueueMoveExact(Container container, Slot srcSlot, Slot dstSlot, int amount, boolean ordinary) {
        enqueueMoveExact(container, srcSlot, dstSlot, amount, ordinary, null);
    }

    private void enqueueMoveExact(Container container, Slot srcSlot, Slot dstSlot, int amount, boolean ordinary,
                                  InputProgress input) {
        if (srcSlot == null || dstSlot == null || srcSlot == dstSlot || amount <= 0) return;
        ItemStack stack = srcSlot.getStack();
        if (stack == null || stack.stackSize <= 0) return;
        if (queue.isEmpty()) {
            verifyCursor = true;
            expectedCursor = null;
        }
        var pickup = new ClickOp(container, srcSlot.slotNumber, 0, MODE_PICKUP);
        pickup.move = new ExactMove(srcSlot, dstSlot, stack.copy(), Math.min(amount, stack.stackSize), ordinary, input);
        pickup.withdraw = true;
        enqueue(pickup);
    }

    /** 普通仓储/玩家格使用最短拆堆路径。大容量计数槽和有特殊拾取规则的槽按实收数量放置。 */
    public void enqueueStorageMove(Container container, Slot src, Slot dst, int amount) {
        enqueuePlannedMove(container, src, dst, amount, true);
    }

    /** Delayed acknowledgements may split one move across several ticks. Keep the
     * surplus on the cursor or in the chest so a pause can settle just this request. */
    public void enqueueWithdrawal(Minecraft mc, Container container, Slot src, Slot dst, int amount) {
        enqueuePlannedMove(container, src, dst, amount, false, InputMode.WITHDRAWAL);
    }

    /** 背包内拆堆可以从空目标格取回，途中漂移时仍由调用方核对总数并归位。 */
    public void enqueuePlayerSplit(Minecraft mc, Container container, Slot src, Slot dst, int amount) {
        boolean reversible = ContainerSlotAdapter.isPlayerInventorySlot(src)
                && ContainerSlotAdapter.isPlayerInventorySlot(dst) && !dst.getHasStack() && dst.canTakeStack(mc.thePlayer);
        enqueuePlannedMove(container, src, dst, amount, reversible, InputMode.WITHDRAWAL);
    }

    public static boolean canBatchMoves(Minecraft mc) {
        return RtsConfig.clickCooldownTicks <= 1 && ClickReceipts.live().allowBurst(mc.getNetHandler());
    }

    /** 机器可能即时吃料。只从玩家格取出和拆堆，绝不向目的格多塞再拿回。 */
    public void enqueueDeposit(Container container, Slot src, Slot dst, int amount) {
        enqueuePlannedMove(container, src, dst, amount, false);
    }

    public void enqueueMachineInput(Container container, Slot src, Slot dst, int amount) {
        enqueuePlannedMove(container, src, dst, amount, false, InputMode.MACHINE);
    }

    // Shared and parallel input buses have strict per-port quotas.
    public void enqueueBusInput(Container container, Slot src, Slot dst, int amount) {
        enqueuePlannedMove(container, src, dst, amount, false, InputMode.BUS);
    }

    private enum InputMode { NONE, MACHINE, BUS, WITHDRAWAL }

    private void enqueuePlannedMove(Container container, Slot src, Slot dst, int amount, boolean canReturn) {
        enqueuePlannedMove(container, src, dst, amount, canReturn, InputMode.NONE);
    }

    private void enqueuePlannedMove(Container container, Slot src, Slot dst, int amount, boolean canReturn,
                                    InputMode mode) {
        ItemStack stack = src == null ? null : src.getStack();
        ItemStack prior = dst == null ? null : dst.getStack();
        InputProgress progress = null;
        if (mode != InputMode.NONE && stack != null && dst != null) {
            inputDrift = false;
            cursorAttempts = extraInput = topUpLimit = 0;
            progress = new InputProgress(Math.min(stack.getMaxStackSize(), dst.getSlotStackLimit()), mode == InputMode.MACHINE);
            progress.withdrawal = mode == InputMode.WITHDRAWAL;
        }
        // 标签不妨碍普通槽按原版规则取半。保留逐拍冷却和每一步的标签核对。
        boolean standardWithdrawal = mode == InputMode.WITHDRAWAL && src != null
                && (ContainerSlotAdapter.isOrdinaryStorageSlot(src) || ContainerSlotAdapter.isPlayerInventorySlot(src));
        if (isIdle() && stack != null && dst != null && src != dst && amount > 0 && amount <= stack.stackSize
                && (mode == InputMode.WITHDRAWAL ? standardWithdrawal && stack.isStackable()
                        && !stack.isItemStackDamageable() : !isSensitiveStack(stack))
                && src.isItemValid(stack) && dst.isItemValid(stack)
                && (prior == null || ClickPrediction.sameKind(stack, prior))) {
            int cap = stack.getMaxStackSize();
            int targetLimit = Math.min(cap, dst.getSlotStackLimit());
            var path = StackTransferPlan.shortest(stack.stackSize, prior == null ? 0 : prior.stackSize, amount,
                    Math.min(cap, src.getSlotStackLimit()), targetLimit, canReturn);
            if (!path.isEmpty()) {
                // On a tie use the adaptive sequence. If a pickup intervenes between
                // acknowledgements, it can still fill the target or return the rest.
                if (mode != InputMode.MACHINE && path.size() == 2 + Math.min(amount, stack.stackSize - amount)) {
                    enqueueMoveExact(container, src, dst, amount, true, progress);
                    return;
                }
                var move = new ExactMove(src, dst, stack.copy(), amount, true,
                        progress);
                verifyCursor = true;
                expectedCursor = null;
                for (var step : path) {
                    var op = new ClickOp(container, (step.fromSource() ? src : dst).slotNumber, step.button(), MODE_PICKUP);
                    op.move = move;
                    op.step = step;
                    enqueue(op);
                }
                return;
            }
        }
        enqueueMoveExact(container, src, dst, amount, false, progress);
    }

    private static boolean matches(ItemStack stack, ItemStack sample, int expected) {
        return expected == 0 ? stack == null : stack != null && stack.stackSize == expected
                && ClickPrediction.sameKind(stack, sample);
    }

    private void prependPlacement(ClickOp pickup, Slot slot, int button) {
        var put = new ClickOp(pickup.owner, slot.slotNumber, button, MODE_PICKUP);
        put.move = pickup.move;
        queue.addFirst(put);
    }

    private void dispatchQueued(Minecraft mc, ClickOp op) {
        ExactMove move = op.move;
        if (move == null) {
            dispatch(mc, op);
            return;
        }
        var inventory = mc.thePlayer.inventory;
        var held = inventory.getItemStack();
        if (!liveSlot(op.owner, move.source) || !liveSlot(op.owner, move.target)) {
            if (move.retryable() && !move.input.withdrawal) { cancelInputForRetry(); return; }
            clear();
            throw new ClickReceipts.Hold("取放物品的槽位已改变，请核对窗口");
        }
        if (op.step != null) {
            var step = op.step;
            Slot clicked = step.fromSource() ? move.source : move.target;
            // An unrelated pickup may have filled part of the last stack while
            // waiting for the pickup acknowledgement. A left click can still top
            // it off. Return the actual remainder, not the old predicted count.
            if ((move.input == null || move.input.withdrawal) && held != null && !step.fromSource() && step.button() == 0 && queue.size() == 1
                    && queue.peekFirst().move == move && queue.peekFirst().step != null
                    && queue.peekFirst().step.fromSource() && queue.peekFirst().step.button() == 0
                    && ContainerSlotAdapter.isPlayerInventorySlot(clicked)
                    && matches(held, move.sample, step.cursor())
                    && matches(move.source.getStack(), move.sample, step.source())
                    && ClickPrediction.sameKind(clicked.getStack(), held) && clicked.isItemValid(held)
                    && clicked.getStack().stackSize > step.target()) {
                var back = queue.peekFirst();
                int capacity = Math.min(clicked.getSlotStackLimit(), held.getMaxStackSize());
                if (capacity == step.target() + step.cursor() - back.step.cursor()) {
                    back.step = null;
                    dispatch(mc, op);
                    return;
                }
            }
            if (!matches(held, move.sample, step.cursor())
                    || !matches(move.source.getStack(), move.sample, step.source())
                    || !(move.input == null ? matches(move.target.getStack(), move.sample, step.target())
                            : move.input.accepts(move, step))
                    || (held == null ? !clicked.canTakeStack(mc.thePlayer) : !clicked.isItemValid(held)
                            || move.input != null && move.input.withdrawal && clicked.getHasStack()
                            && !ItemStack.areItemStackTagsEqual(clicked.getStack(), held))) {
                if (move.retryable()) { cancelInputForRetry(); return; }
                clear();
                throw new ClickReceipts.Hold("拆堆途中槽位或光标发生变化，请核对持物");
            }
            if (move.input != null && move.input.extra() > 0) {
                var back = queue.peekFirst();
                int extra = move.input.extra();
                if (back == null || back.move != move || back.step == null || !back.step.fromSource()
                        || back.step.button() != 0 || back.step.cursor() < extra || queue.size() != 1) {
                    cancelInputForRetry();
                    return;
                }
                int left = back.step.cursor() - extra;
                if (left == 0) queue.removeFirst();
                else back.step = new StackTransferPlan.Step(true, 0, back.step.source(), back.step.target(), left);
                extraInput = extra;
            }
            // 只有整组左键补满时，机器在途吃料才会减少退回量。记录这次点击实际能投的上限。
            dispatch(mc, op);
            if (move.input != null && !move.input.withdrawal && !step.fromSource() && step.button() == 0
                    && step.cursor() == move.sample.stackSize && step.cursor() > move.requested
                    && step.target() + move.requested == move.input.limit) {
                topUpLimit = Math.min(step.cursor(), move.input.limit);
            }
            return;
        }
        if (!op.withdraw) {
            if (held == null || !ClickPrediction.sameKind(held, move.sample)) {
                if (move.retryable()) { cancelInputForRetry(); return; }
                clear();
                throw new ClickReceipts.Hold("拆分时光标物品已改变，请核对持物");
            }
            var dest = op.owner.getSlot(op.slotNumber);
            // A pipe or another pickup can fill the reserved slot between replies.
            // Do not swap the cursor with its new contents. Return only to the original source.
            if (!fits(move, dest, held, op.mouseButton == 0 ? held.stackSize : 1)) {
                if (move.retryable()) { cancelInputForRetry(); return; }
                clear();
                if (dest != move.source && move.source.isItemValid(held)
                        && fits(move, move.source, held, held.stackSize)) {
                    dispatch(mc, new ClickOp(op.owner, move.source.slotNumber, 0, MODE_PICKUP));
                    return;
                }
                throw new ClickReceipts.Hold("放入槽位已被占用，请核对持物");
            }
            dispatch(mc, op);
            return;
        }
        if (held != null || !ClickPrediction.sameKind(move.source.getStack(), move.sample)) {
            if (move.retryable()) { cancelInputForRetry(); return; }
            clear();
            throw new ClickReceipts.Hold("取物前来源或光标已变化，请核对持物");
        }
        dispatch(mc, op);
        ItemStack picked = inventory.getItemStack();
        if (picked == null || !ClickPrediction.sameKind(picked, move.sample) || picked.stackSize <= 0) {
            clear(); // No verified stack to place. The caller still checks the transfer receipt.
            return;
        }
        int take = Math.min(picked.stackSize, move.requested);
        int remainder = picked.stackSize - take;
        // Prepend in reverse so chained moves retain their original order.
        if (remainder < take) {
            prependPlacement(op, move.target, 0);
            for (int i = 0; i < remainder; i++) prependPlacement(op, move.source, 1);
        } else {
            prependPlacement(op, move.source, 0);
            for (int i = 0; i < take; i++) prependPlacement(op, move.target, 1);
        }
    }

    private static boolean fits(ExactMove move, Slot slot, ItemStack held, int amount) {
        ItemStack current = slot.getStack();
        if (current != null && (!current.isItemEqual(held) || !ItemStack.areItemStackTagsEqual(current, held)))
            return false;
        int limit = slot.getSlotStackLimit();
        if (ContainerSlotAdapter.isPlayerInventorySlot(slot)) limit = Math.min(limit, held.getMaxStackSize());
        // Some bulk slots report a vanilla stack limit despite having held the whole
        // count before our pickup. Returning up to that observed count is safe.
        if (slot == move.source) limit = Math.max(limit, move.sample.stackSize);
        return amount <= (long) limit - (current == null ? 0 : current.stackSize);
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

        if (queue.isEmpty()) {
            verifyCursor = true;
            expectedCursor = null;
        }
        int totalToPlace = slotsFillable * amountPerSlot;
        var targets = dstSlots.subList(0, slotsFillable);
        boolean plainGrid = fastBurstEnabled && !isSensitiveStack(srcStack)
                && targets.stream().allMatch(slot -> (slot.inventory instanceof net.minecraft.inventory.InventoryCrafting
                        || "appeng.container.slot.SlotCraftingMatrix".equals(slot.getClass().getName()))
                        && !slot.getHasStack() && slot.isItemValid(srcStack) && slot.getSlotStackLimit() >= amountPerSlot);
        // Vanilla right pickup takes ceil(n/2). Two equal halves need only four clicks.
        if (plainGrid && slotsFillable == 2 && totalToPlace == available) {
            enqueueRightClick(container, srcSlot.slotNumber);
            enqueueLeftClick(container, targets.get(0).slotNumber);
            enqueueLeftClick(container, srcSlot.slotNumber);
            enqueueLeftClick(container, targets.get(1).slotNumber);
            return totalToPlace;
        }
        boolean half = plainGrid && (available + 1) / 2 >= totalToPlace;
        if (half) enqueueRightClick(container, srcSlot.slotNumber);
        else enqueueLeftClick(container, srcSlot.slotNumber);
        int cursorRem = half ? (available + 1) / 2 : available;
        int excess = cursorRem - totalToPlace;
        int individual = excess == 0 ? totalToPlace - amountPerSlot + 1 : totalToPlace + 1;
        if (plainGrid && slotsFillable == 1 && excess + 1 < individual) {
            for (int i = 0; i < excess; i++) enqueueRightClick(container, srcSlot.slotNumber);
            enqueueLeftClick(container, targets.get(0).slotNumber);
            return totalToPlace;
        }
        // Normal left drag divides the cursor evenly. Start/end on an actual matrix slot
        // (these two phases ignore the slot number), never send a click outside the window.
        int trim = excess < slotsFillable ? 0 : excess;
        int dragCost = trim + slotsFillable + 2 + (excess > trim ? 1 : 0);
        if (plainGrid && slotsFillable > 1 && dragCost < individual
                && targets.stream().allMatch(container::canDragIntoSlot)) {
            for (int i = 0; i < trim; i++) enqueueRightClick(container, srcSlot.slotNumber);
            int first = targets.get(0).slotNumber;
            enqueue(new ClickOp(container, first, 0, MODE_DRAG));
            for (Slot target : targets) enqueue(new ClickOp(container, target.slotNumber, 1, MODE_DRAG));
            enqueue(new ClickOp(container, first, 2, MODE_DRAG));
            if (excess > trim) enqueueLeftClick(container, srcSlot.slotNumber);
            return totalToPlace;
        }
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
            clear();
            return false;
        }
        Container open = mc.thePlayer.openContainer;
        boolean swapToPlayerInv = (op.windowId == 0
                && open != mc.thePlayer.inventoryContainer
                && (open == null || open.windowId == 0));
        if (!swapToPlayerInv && (open == null || open.windowId != op.windowId)) {
            clear();
            if (ClickReceipts.dispatching()) throw new ClickReceipts.Hold("窗口编号变化，已取消后续点击");
            return false;
        }
        Container activeContainer = swapToPlayerInv ? mc.thePlayer.inventoryContainer : open;
        boolean changed = op.checkSlot && !ClickPrediction.same(op.slotBefore, getSlotStack(activeContainer, op.slotNumber))
                || verifyCursor && !ClickPrediction.same(expectedCursor, mc.thePlayer.inventory.getItemStack());
        if (op.owner == activeContainer && changed && op.move != null && op.move.retryable()) {
            cancelInputForRetry();
            return false;
        }
        if (op.owner != activeContainer || changed) {
            clear();
            if (ClickReceipts.dispatching()) throw new ClickReceipts.Hold("窗口、来源槽或光标物品已变化，停止剩余点击");
            return false;
        }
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
        long dispatched = dispatchCount();
        Boolean prevBogo = setBogoCanTakeStack(true);
        if (swapToPlayerInv) {
            mc.thePlayer.openContainer = mc.thePlayer.inventoryContainer;
        }
        try {
            dispatchQueued(mc, op);
            boolean allowBurst = !firstOpTouchedSensitive && ClickReceipts.live().allowBurst(mc.getNetHandler());
            boolean sameMove = op.move != null && op.move.ordinary && ClickReceipts.dispatching() && RtsConfig.clickCooldownTicks <= 1
                    && !PortClickReceipt.capturing();
            if ((fastBurstEnabled || sameMove) && allowBurst) {
                // 对安全的无 NBT / 无耐久可堆叠普通物品启用类似 NEI 的快速摆格连点；
                // 严禁将带 NBT / 带耐久 / 不可堆叠物品的拾取操作卷入同 tick 突发连点！
                int burst = 1;
                while (burst < MAX_FAST_CRAFT_BURST && !ClickReceipts.live().rejected()) {
                    ClickOp next = queue.peekFirst();
                    if (next == null || (sameMove && next.move != op.move)) {
                        break;
                    }
                    ItemStack curCursor = mc.thePlayer.inventory.getItemStack();
                    boolean curSensitive = isSensitiveStack(curCursor);
                    ItemStack nextTarget = getSlotStack(activeContainer, next.slotNumber);
                    boolean nextHasStack = nextTarget != null && nextTarget.getItem() != null;
                    boolean nextSensitive = nextHasStack && isSensitiveStack(nextTarget);
                    if (!CooldownPolicy.canContinueFastBurst(
                            fastBurstEnabled || sameMove, firstOpTouchedSensitive, curSensitive,
                            burst, MAX_FAST_CRAFT_BURST,
                            next.owner == op.owner && next.windowId == op.windowId, next.mode, next.slotNumber,
                            nextHasStack, nextSensitive)) {
                        break;
                    }
                    queue.pollFirst();
                    dispatchQueued(mc, next);
                    burst++;
                }
            } else if (allowBurst && op.mode == MODE_PICKUP && op.mouseButton == 1) {
                // 将同一容器同一槽位上的连续单件右键放置聚合成单 tick 突发连点（类似 MouseTweaks 手感）
                int burst = 1;
                while (burst < MAX_RIGHT_CLICK_BURST && !ClickReceipts.live().rejected()) {
                    ClickOp next = queue.peekFirst();
                    if (next == null || next.owner != op.owner || next.windowId != op.windowId
                            || next.mode != MODE_PICKUP || next.mouseButton != 1
                            || next.slotNumber != op.slotNumber) {
                        break;
                    }
                    queue.pollFirst();
                    dispatchQueued(mc, next);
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
        verifyCursor = !queue.isEmpty();
        expectedCursor = verifyCursor ? ItemStack.copyItemStack(mc.thePlayer.inventory.getItemStack()) : null;
        // clickCooldownTicks=1 -> 普通可堆叠物品冷却为 0（满速 20Hz），拿起 IC2 / NBT / 不可堆叠物品后强制等待 4 tick！
        cooldown = CooldownPolicy.computePostClickCooldown(
                RtsConfig.clickCooldownTicks,
                !queue.isEmpty(),
                isPickupFromNonEmptySlot,
                isNbtOrDamageableOrUnstackable);
        return !inputDrift || dispatchCount() != dispatched;
    }

    /** Called by the shared inventory helper after it has bound the real player container. */
    public static void playerClick(Minecraft mc, int slot, int button, int mode) {
        send(mc, new ClickOp(mc.thePlayer.inventoryContainer, slot, button, mode), null);
    }

    private long dispatchCount;

    /** Monotonic across clear() so a failed precondition cannot masquerade as a pending send. */
    public long dispatchCount() { return dispatchCount; }

    private void dispatch(Minecraft mc, ClickOp op) { send(mc, op, this); }

    private static void send(Minecraft mc, ClickOp op, GuiClickDriver driver) {
        // Binnie's paged inventory reconciles the actual active tab after a rejection.
        if (!ClickReceipts.dispatching() || PortClickReceipt.capturing()) {
            if (driver != null) driver.dispatchCount++;
            mc.playerController.windowClick(op.windowId, op.slotNumber, op.mouseButton, op.mode, mc.thePlayer);
            return;
        }
        ClickReceipts receipt = ClickReceipts.live();
        if (mc.thePlayer.openContainer != op.owner || op.owner.windowId != op.windowId
                || !receipt.arm(mc.getNetHandler(), op.owner, op.windowId, op.slotNumber, op.mouseButton, op.mode)) {
            throw new ClickReceipts.Hold("窗口已变化，停止剩余点击");
        }
        String before = FailureLog.describe(() -> facts(mc, op));
        boolean returned = false;
        try {
            var prediction = new ClickPrediction(mc.thePlayer.inventory, op.owner, op.slotNumber, op.mode);
            if (driver != null) driver.dispatchCount++;
            mc.playerController.windowClick(op.windowId, op.slotNumber, op.mouseButton, op.mode, mc.thePlayer);
            if (op.storageShift) prediction.recordStorageShift(receipt);
            else prediction.record(receipt, op.output);
            returned = true;
        } catch (RuntimeException | LinkageError failure) {
            FailureLog.record(mc, "点击异常", receipt.detail(), "无法排除点击已生效", failure);
            throw new ClickReceipts.Hold("窗口点击异常，已停止后续操作");
        } finally {
            receipt.finishSend(returned);
        }
        FailureLog.event("CLICK_PENDING " + receipt.detail() + " slot=" + op.slotNumber + " mode=" + op.mode
                + " button=" + op.mouseButton + " before=" + before + " predicted=" + FailureLog.describe(() -> facts(mc, op)));
        if (!receipt.canContinue() && !receipt.rejected()) throw new ClickReceipts.Hold("未能核实本次点击，请检查窗口和物品");
    }

    private static String facts(Minecraft mc, ClickOp op) {
        return stack(getSlotStack(op.owner, op.slotNumber)) + "/cursor=" + stack(mc.thePlayer.inventory.getItemStack());
    }

    private static String stack(ItemStack item) {
        return item == null ? "-" : net.minecraft.item.Item.getIdFromItem(item.getItem()) + "@"
                + item.getItemDamage() + "x" + item.stackSize;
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

    /** Never click outside, swap with an unrelated stack or use a protected hotbar slot. */
    public boolean ensureCursorEmpty(Minecraft mc, Container container) {
        return ensureCursorEmpty(mc, container, false);
    }

    public boolean ensureCursorEmpty(Minecraft mc, Container container, boolean requireWholeStack) {
        return ensureCursorEmpty(mc, container, requireWholeStack, null);
    }

    /** Prefer the vacated player slot when the entire cursor fits, including its own hotbar slot. */
    public boolean ensureCursorEmpty(Minecraft mc, Container container, boolean requireWholeStack, Slot origin) {
        if (mc == null || mc.thePlayer == null) return true;
        ItemStack held = mc.thePlayer.inventory.getItemStack();
        if (held == null) {
            cursorAttempts = 0;
            return true;
        }
        if (hasQueuedOps()) return false;
        Slot destination = origin != null && liveSlot(container, origin) && !origin.getHasStack()
                && origin.inventory == mc.thePlayer.inventory && origin.getSlotIndex() >= 0 && origin.getSlotIndex() < 36
                && room(origin, held) >= held.stackSize
                ? origin : cursorDestination(container, held, requireWholeStack ? held.stackSize : 1);
        if (destination == null || ++cursorAttempts > 36) {
            if (ClickReceipts.dispatching()) {
                throw new ClickReceipts.Hold("光标物品没有安全落点，请腾出主背包并核对持物");
            }
            HeadlessContainerHelper.requestPlayerHandoff(mc);
            return false;
        }
        expectedCursor = held.copy();
        verifyCursor = true;
        enqueueLeftClick(container, destination.slotNumber);
        return false;
    }

    public static Slot cursorDestination(Container container, ItemStack held) {
        return cursorDestination(container, held, 1);
    }

    public static Slot cursorDestination(Container container, ItemStack held, int requiredSpace) {
        return cursorSpace(container, held, requiredSpace).first();
    }

    public static int room(Slot slot, ItemStack stack) {
        if (!slot.isItemValid(stack)) return 0;
        ItemStack in = slot.getStack();
        if (in != null && (!in.isItemEqual(stack) || !ItemStack.areItemStackTagsEqual(in, stack))) return 0;
        return Math.max(0, Math.min(stack.getMaxStackSize(), slot.getSlotStackLimit()) - (in == null ? 0 : in.stackSize));
    }

    record CursorSpace(Slot first, int capacity) {}

    static CursorSpace cursorSpace(Container container, ItemStack held, int requiredSpace) {
        Slot empty = null, merge = null;
        int capacity = 0;
        long seen = 0;
        // 归还刚倒空的单元时，服务端可能仍区分空标签和无标签。优先落到实际空格。
        boolean preferEmpty = held.getItem() instanceof net.minecraftforge.fluids.IFluidContainerItem
                && held.hasTagCompound() && held.getTagCompound().hasNoTags();
        for (Object obj : container.inventorySlots) {
            if (!(obj instanceof Slot s) || !liveSlot(container, s) || s.getSlotIndex() < 9 || s.getSlotIndex() >= 36
                    || !ContainerSlotAdapter.isPlayerInventorySlot(s)
                    || ContainerSlotAdapter.isExcludedEquipmentSlot(s)) continue;
            int room = room(s, held);
            // Some modded windows expose a second view of the same inventory index.
            long bit = 1L << s.getSlotIndex();
            if (room < requiredSpace || (seen & bit) != 0) continue;
            seen |= bit;
            capacity += room;
            if (!s.getHasStack()) {
                if (empty == null) empty = s;
            } else if (merge == null) merge = s;
            if (capacity >= held.stackSize && (preferEmpty ? empty : merge) != null) break;
        }
        return new CursorSpace(preferEmpty && empty != null || merge == null ? empty : merge, capacity);
    }
}
