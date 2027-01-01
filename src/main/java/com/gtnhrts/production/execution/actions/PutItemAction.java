package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.TransferBalance;
import com.gtnhrts.production.execution.ItemMovements;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.FunctionalDrawer;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationRegistry.StorageSelector;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 100% 合法生存模式的容器投料步骤：走向任意漏斗、锅炉、发电机、熔炉、电池箱、星系加注机或箱子，
 * 打开其真实 GUI 窗口，并将精确数量的物品从玩家背包点击放入合法目标槽位并核验双端实测增量。
 */
public final class PutItemAction implements IExecutionStep {
    /**
     * [FIX-061 / DOT-PUT-BATTERYBUFFER + BUG-059]：容器投料目的槽上限、实测转移核验与流体容器防误入电池槽策略（零 Minecraft 类依赖）。
     */
    public static final class PutSlotPolicy {
        private PutSlotPolicy() {}

        /** 计算目的槽的真实物理容量上限（取目的槽 {@code slotStackLimit} 与物品自身 {@code itemMaxStackSize} 的较小值）。 */
        public static int computeEffectiveSlotCapacity(int slotStackLimit, int itemMaxStackSize) {
            if (slotStackLimit <= 0 || itemMaxStackSize <= 0) {
                return 0;
            }
            return Math.min(slotStackLimit, itemMaxStackSize);
        }

        /** 计算目的槽当前剩余可装填件数（严格遵守单槽上限为 1 的 GT 电池箱 {@code MTEBasicBatteryBuffer} 等特殊槽位）。 */
        public static int computeRemainingSlotSpace(int slotStackLimit, int itemMaxStackSize, int currentStackSize) {
            int cap = computeEffectiveSlotCapacity(slotStackLimit, itemMaxStackSize);
            return Math.max(0, cap - Math.max(0, currentStackSize));
        }

        /** 计算单次向指定目的槽请求搬移的合法物品数量（若目的槽无剩余空间则返回 0，严禁下界强拉为 1）。 */
        public static int computePlannedMoveCount(int remainingNeed,
                                                  int sourceStackSize,
                                                  int slotStackLimit,
                                                  int itemMaxStackSize,
                                                  int currentDestStackSize) {
            if (remainingNeed <= 0 || sourceStackSize <= 0) {
                return 0;
            }
            int space = computeRemainingSlotSpace(slotStackLimit, itemMaxStackSize, currentDestStackSize);
            if (space <= 0) {
                return 0;
            }
            return Math.min(remainingNeed, Math.min(sourceStackSize, space));
        }

        /** Return transfers require matching changes in the selected slot, the whole bag and the destination. */
        public static boolean confirmedReturn(int requested, int playerDecrease, int slotDecrease, long storageIncrease) {
            return playerDecrease == slotDecrease
                    && new TransferBalance(requested, playerDecrease, storageIncrease).paired() > 0;
        }

        /** 根据点击同步前后玩家侧（主背包+光标）持有的目标物品实测差额，计算真实入槽数量，杜绝未入槽乐观虚报完成。 */
        public static int computeVerifiedMovedCount(int playerBefore, int playerAfter, int requestedMove) {
            if (requestedMove <= 0 || playerBefore <= playerAfter) {
                return 0;
            }
            return Math.min(requestedMove, playerBefore - playerAfter);
        }

        /**
         * [BUG-059 / DOT-GC-PUT-02]：判断当待装填物品属于流体容器（如 GT {@code @30709} 硝基燃料单元、通用流体单元、燃料罐、水桶）时，
         * 是否应跳过仅限电力充放电的专用电池槽（如 Galacticraft {@code ContainerFuelLoader} 第 0 槽 {@code SlotSpecific(IItemElectric)}）：
         * 因 GT5U {@code MetaBaseItem} 在基类上统一实现了电力物品接口，{@code SlotSpecific.isItemValid} 会对所有 GT 元物品误返 true，
         * 必须跳过纯电力槽使燃料单元精准落入第 1 槽燃料容器槽，同时对真正的非流体电池（{@code sampleIsFluidContainer == false}）完全放行。
         */
        public static boolean shouldSkipElectricDischargeSlotForFluidContainer(boolean sampleIsFluidContainer,
                                                                               String slotClassName,
                                                                               boolean slotSpecificInverted,
                                                                               List<String> specificValidClassNames) {
            if (!sampleIsFluidContainer) {
                return false;
            }
            String cls = slotClassName != null ? slotClassName.toLowerCase(Locale.ROOT) : "";
            if (cls.contains("slotbattery") || cls.contains("slotdischarge")
                    || cls.contains("slotenergy") || cls.contains("slotcharger")) {
                return true;
            }
            if (!slotSpecificInverted && specificValidClassNames != null && !specificValidClassNames.isEmpty()) {
                boolean anyElectric = false;
                boolean anyNonElectric = false;
                for (String vc : specificValidClassNames) {
                    if (vc == null || vc.isEmpty()) continue;
                    String lower = vc.toLowerCase(Locale.ROOT);
                    if (lower.contains("electric") || lower.contains("energy") || lower.contains("battery")) {
                        anyElectric = true;
                    } else {
                        anyNonElectric = true;
                    }
                }
                return anyElectric && !anyNonElectric;
            }
            return false;
        }
    }
    private enum Phase {
        WALK_AND_OPEN,
        INSERTING,
        CLOSING,
        TERMINAL_CLOSED
    }

    private BlockPos3 targetPos;
    private final List<StorageSelector.DepositCandidate> terminalChoices;
    private boolean noTerminalSpace, reopenedTerminal;
    private StorageTransferBalance terminalMove;
    private Object terminalConnection;
    private int terminalSlot = -1;
    private ItemStack terminalStack;
    private Container aeWindow;
    private final Ae2WindowCache network = new Ae2WindowCache();
    private FunctionalDrawerAction drawer;
    private UnifiedStorageBridge.FluidExchange drain;
    private Ae2FluidTransfer aeFluid;
    private Ae2FluidTransfer.Recheck fluidRecheck;
    private boolean drainDrawer;

    public static PutItemAction drainContainer(BlockPos3 pos, ItemStack stack, int slot,
                                               UnifiedStorageBridge.FluidExchange exchange, boolean drawer) {
        var action = new PutItemAction(pos, exchange.fluid(), stack, slot, null);
        action.drain = exchange;
        action.drainDrawer = drawer;
        action.remainingCount = 1;
        return action;
    }

    public PutItemAction(BlockPos3 pos, ItemKey item, ItemStack stack, int slot) {
        this(pos, item, stack, slot, List.of());
    }

    public PutItemAction(BlockPos3 pos, ItemKey item, ItemStack stack, int slot,
                         List<StorageSelector.DepositCandidate> choices) {
        targetPos = pos;
        itemKey = item;
        remainingCount = stack.stackSize;
        terminalSlot = slot;
        terminalStack = stack.copy();
        terminalChoices = choices == null ? null : new ArrayList<>(choices);
        walkAction = choices == null ? new WalkAndOpenAction(pos, "Container@" + pos)
                : WalkAndOpenAction.storage(pos, "Container@" + pos, null);
        walkAction.reservePlayerSlot(slot);
    }

    /** Order returns move at most the credited portion of one specific stack. Never retry an uncertain click. */
    public static PutItemAction orderReturn(BlockPos3 pos, ItemKey key, ItemStack stack, int slot, int count,
                                             java.util.function.BooleanSupplier valid) {
        if (count <= 0 || count > stack.stackSize) throw new IllegalArgumentException("Invalid order return count");
        var action = new PutItemAction(pos, key, stack, slot, null);
        action.returnValid = java.util.Objects.requireNonNull(valid);
        action.remainingCount = count;
        return action;
    }

    private int originalSlot = -1;
    private int returnedSlot = -1;

    public PutItemAction preferOriginalSlot(int index) {
        if (returnValid != null) originalSlot = index;
        return this;
    }

    public int returnedSlot() { return returnedSlot; }

    private java.util.function.BooleanSupplier returnValid;
    private Container returnWindow;
    private int returnWindowId;
    private long destinationBefore, networkRevision;
    private boolean attemptedReturn;
    private boolean ambiguousTool;

    static boolean possibleToolRefill(ItemStack original, ItemStack now, int decrease, long increase, boolean accepted) {
        return accepted && decrease == 0 && increase == 1 && original != null && original.getMaxStackSize() == 1
                && com.gtnhrts.interaction.click.ClickPrediction.same(original, now);
    }

    public boolean attemptedReturn() { return attemptedReturn; }
    public boolean hasPendingReturn() {
        return tankClick != null || returnValid != null && (awaitingMoveVerify || !clicker.isIdle() || drawer != null && drawer.pending());
    }

    private int exactCount(ItemStack stack) {
        // IC2 查看空单元时可能补上空 NBT。以收料、归仓和点击确认共用的物品判定为准。
        return MachineTransfer.count(stack, terminalStack);
    }

    private long networkCount(UnifiedStorageBridge.Ae2Snapshot snapshot) {
        long count = 0;
        for (var entry : snapshot.entries()) if (exactCount(entry.template) > 0) count += entry.count;
        return count;
    }

    private boolean receivedReturn(Minecraft mc, Container open, boolean ae, int decrease) {
        long increase;
        if (ae) {
            var sync = UnifiedStorageBridge.readAe2Snapshot(mc, open);
            increase = sync.available() && sync.inventoryRevision() > networkRevision
                    ? networkCount(sync) - destinationBefore : -1L;
        } else {
            Slot dest = open.getSlot(pendingMoveDstSlotNumber);
            increase = exactCount(dest.getStack()) - destinationBefore;
        }
        var source = mc.thePlayer.inventory.mainInventory[terminalSlot];
        int slotDecrease = terminalStack.stackSize - movedTotal - exactCount(source);
        boolean confirmed = PutSlotPolicy.confirmedReturn(pendingMoveRequested, decrease, slotDecrease, increase);
        if (!confirmed && terminalMove != null && decrease == pendingMoveRequested && slotDecrease == decrease
                && (source == null || exactCount(source) > 0) && mc.thePlayer.inventory.getItemStack() == null
                && terminalMove.acceptedDeposit(open, mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z)))
            return true;
        ambiguousTool = !ae && returnValid != null && pendingMoveRequested == 1 && slotDecrease == 0
                && possibleToolRefill(terminalStack, source, decrease, increase, terminalMove != null
                    && terminalMove.acceptedDeposit(open, mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z)));
        if (!confirmed && pendingMoveSettleTicks == 1) {
            com.gtnhrts.FailureLog.event("归仓核对 " + itemKey.displayName + " 预期=" + pendingMoveRequested
                    + " 背包减少=" + decrease + " 原槽减少=" + slotDecrease + " 仓库增加=" + increase);
        }
        return confirmed;
    }
    private final ItemKey itemKey;
    public ItemKey pendingItem() { return itemKey; }
    private int remainingCount;
    private GtTankClick tankClick;
    private WalkAndOpenAction walkAction;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private Phase phase = Phase.WALK_AND_OPEN;
    private int syncTicks;
    private int movedTotal, tankRetries, itemReopens;

    public int confirmedReturnCount() { return movedTotal; }

    private void creditTank(int amount) {
        // 部分倒出只记实际液量。容器仍有余液，本次不再选它，也不算作整只已空。
        if (tankClick.partiallyEmptied(amount)) {
            phase = Phase.CLOSING;
        } else {
            movedTotal += tankClick.cellCount();
            remainingCount = Math.max(0, remainingCount - tankClick.cellCount());
        }
        tankRetries = 0;
        var fluid = ItemKey.fluid(tankClick.fluidName());
        if (tankClick.machineInput()) {
            ItemMovements.machine(ItemMovements.Action.LOAD, fluid, amount, true, targetPos, -1, -1);
            return;
        }
        StationRegistry.get().rememberMove(targetPos, fluid, amount, false);
        ItemMovements.move(ItemMovements.Action.STORE, fluid, amount, ItemMovements.bag(-1),
                ItemMovements.at(targetPos, -1));
    }
    private int attempts;
    /** [FIX-061]：固体槽位搬移点击后的服务端同步校验事务，防止单槽上限拒绝时虚报 movedTotal。 */
    private boolean awaitingMoveVerify;
    private int pendingMoveDstSlotNumber = -1;
    private int pendingMoveRequested;
    private int pendingMovePlayerBefore;
    private int pendingMoveSettleTicks;
    /** 本次开窗期间已被证实无法再接纳更多目标物品的目的槽编号黑名单（自动顺延至下一空槽）。 */
    private final Set<Integer> rejectedDestSlotNumbers = new HashSet<>();
    private String failureReason = "";

    public PutItemAction(BlockPos3 targetPos, ItemKey itemKey, int count) {
        this.terminalChoices = null;
        this.targetPos = targetPos;
        this.itemKey = itemKey;
        this.remainingCount = Math.max(1, count);
        this.walkAction = new WalkAndOpenAction(targetPos, "Container@" + targetPos);
    }

    @Override
    public Status tick(Minecraft mc) {
        if (phase == Phase.TERMINAL_CLOSED) {
            if (remainingCount > 0 && mc != null && mc.thePlayer != null && mc.theWorld != null
                    && terminalChoices != null && aeWindow == null && tryAnotherStorage(mc, true))
                return Status.RUNNING;
            return terminalResult();
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        if (fluidRecheck != null) return fluidRecheck.tick(mc);
        if (!WorldStation.isZeroWalkVirtualStorage(targetPos)
                && GtMachineInspector.usesSeparatePorts(mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z))) {
            failureReason = RtsI18n.zhEn("多方块请使用输入总线或输入仓 ", "Use the input bus or hatch ") + targetPos;
            cancel(mc);
            return Status.FAILED;
        }
        if (returnValid != null && phase != Phase.CLOSING && !returnValid.getAsBoolean()) {
            if (hasPendingReturn()) throw new ClickReceipts.Hold("归仓过程中容器或权限变化，请核对背包和容器");
            failureReason = RtsI18n.zhEn("归仓容器或权限已变化", "Return destination or permission changed");
            cancel(mc);
            return Status.FAILED;
        }
        if ((drain == null || drainDrawer) && drawer == null && phase == Phase.WALK_AND_OPEN
                && !WorldStation.isZeroWalkVirtualStorage(targetPos)) {
            TileEntity host = mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z);
            if (drainDrawer) {
                var tanks = FunctionalDrawer.tanks(host);
                var tank = tanks == null ? null : tanks.destination(drain.fluid(), drain.amount());
                if (tank == null) {
                    failureReason = RtsI18n.zhEn("流体抽屉或剩余容量已变化", "Fluid drawer or space changed");
                    return Status.FAILED;
                }
                drawer = FunctionalDrawerAction.liquid(mc, targetPos, host, terminalSlot, terminalStack, clicker, tank, drain);
            } else if (FunctionalDrawer.isDrawer(host)) {
                var selected = terminalStack == null ? null : terminalStack.copy();
                if (selected != null) selected.stackSize -= movedTotal;
                drawer = new FunctionalDrawerAction(mc, targetPos, host, itemKey, remainingCount, terminalSlot, selected, clicker);
            }
        }
        if (drawer != null) {
            Status result = drawer.tick(mc);
            if (returnValid != null && drawer.pending()) attemptedReturn = true;
            failureReason = drawer.failure();
            return result;
        }
        if (terminalChoices != null && clicker.dispatchCount() == 0 && mc.thePlayer.inventory.getItemStack() != null) {
            failureReason = RtsI18n.zhEn("存入前光标已有物品 ", "Cursor occupied before deposit at ") + targetPos;
            HeadlessContainerHelper.requestPlayerHandoff(mc);
            if (phase == Phase.WALK_AND_OPEN) walkAction.cancel(mc);
            return Status.FAILED;
        }
        if (!StorageAccessConfig.get().canPutDirectly(targetPos)
                || (drain != null || terminalChoices != null) && StationRegistry.get().isAutomationBufferStorage(mc.theWorld, targetPos)
                || (terminalSlot >= 0 && !StationRegistry.get().acceptsTerminalDeposit(targetPos,
                        com.gtnhrts.navigation.control.InputOverrideHandler.getPlayerFeet(mc.thePlayer)))) {
            if (aeFluid != null) throw new ClickReceipts.Hold(RtsI18n.zhEn("ME 卸液权限已变化，请核对容器",
                    "ME deposit access changed. Check the container"));
            failureReason = RtsI18n.zhEn("目标禁止存入物品 ", "Deposit disabled at ") + targetPos;
            cancel(mc);
            return Status.FAILED;
        }
        switch (phase) {
            case WALK_AND_OPEN: {
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = walkAction.getFailureReason();
                    if (terminalChoices != null && walkAction.interruptedStorageSync() && tryAnotherStorage(mc, true))
                        return Status.RUNNING;
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    Container opened = HeadlessContainerHelper.getOpenServerContainer(mc);
                    if (opened != null) {
                        returnWindow = opened;
                        returnWindowId = opened.windowId;
                    }
                    if (UnifiedStorageBridge.isAe2MonitorableContainer(opened)) aeWindow = opened;
                    phase = Phase.INSERTING;
                }
                return Status.RUNNING;
            }

            case INSERTING: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null && tryReconcileWindowLoss(mc))
                    return phase == Phase.TERMINAL_CLOSED && (remainingCount == 0 || terminalChoices == null)
                            ? terminalResult() : Status.RUNNING;
                if (returnValid != null && (open == null || open != returnWindow || open.windowId != returnWindowId)) {
                    if (awaitingMoveVerify) throw new ClickReceipts.Hold("归仓窗口在确认前已变化，请核对背包和容器");
                    failureReason = RtsI18n.zhEn("归仓窗口已变化", "Return window changed");
                    return Status.FAILED;
                }
                boolean ae = UnifiedStorageBridge.isAe2MonitorableContainer(open);
                if ((aeWindow != null && (aeWindow != open || !network.matches(mc, open, targetPos)))
                        || ((drain != null || WorldStation.AE2_WIRELESS_POS.equals(targetPos)) && !ae)) {
                    StationRegistry.get().invalidateAe2Snapshot(targetPos);
                    if (aeFluid != null) throw new ClickReceipts.Hold(RtsI18n.zhEn("ME 卸液时窗口已变化，请核对容器",
                            "ME window changed during deposit. Check the container"));
                    failureReason = RtsI18n.zhEn("存入时 AE2 窗口已变化", "AE2 window changed during deposit");
                    return Status.FAILED;
                }
                if (terminalWindowChanged(mc, open)) {
                    failureReason = RtsI18n.zhEn("存入时窗口已变化 ", "Deposit window changed at ") + terminalSource();
                    if (open == null && returnWindow != null && mc.thePlayer.openContainer == mc.thePlayer.inventoryContainer
                            && tryAnotherStorage(mc, true)) return Status.RUNNING;
                    return Status.FAILED;
                }
                if (open == null) {
                    if (tankClick != null && tankClick.hasSentFluidClick()) {
                        if (++syncTicks < 60) return Status.RUNNING;
                        throw new ClickReceipts.Hold(RtsI18n.zhEn("丢窗后未确认容器余量", "Could not verify fluid after window closed"));
                    }
                    if (terminalSlot >= 0) return terminalResult();
                    return movedTotal > 0 ? Status.DONE : Status.FAILED;
                }
                if (drain != null) {
                    if (aeFluid == null) {
                        if (!network.observe(mc, open, targetPos)) return Status.RUNNING;
                        if (network.published() && UnifiedStorageBridge.readAe2Snapshot(mc, open).fluidChannel())
                            aeFluid = Ae2FluidTransfer.drain(mc, open, clicker, terminalSlot, terminalStack);
                        if (aeFluid == null) {
                            failureReason = RtsI18n.zhEn("请检查 ME 流体通道、容器和背包空位",
                                    "Check the ME fluid channel, container and inventory space");
                            phase = Phase.CLOSING;
                        }
                        return Status.RUNNING;
                    }
                    if (!aeFluid.tick(mc, targetPos, network, clicker)) return Status.RUNNING;
                    failureReason = aeFluid.failure();
                    fluidRecheck = aeFluid.recheckAfterRejection(mc, targetPos);
                    creditNetworkFluid(aeFluid.amount());
                    aeFluid = null;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (tankClick != null) {
                    int stored = tankClick.advance(mc, open,
                            mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z), clicker);
                    if (stored == 0) return Status.RUNNING;
                    if (stored < 0 && ++tankRetries <= 3) {
                        tankClick = null;
                        return Status.RUNNING;
                    }
                    if (stored < 0) {
                        failureReason = RtsI18n.zhEn("储罐或容器持续变化", "Tank or container keeps changing");
                        phase = Phase.CLOSING;
                    }
                    else {
                        creditTank(stored);
                        if (!tankClick.machineInput()) StationRegistry.get().recordOpenStorageContainer(targetPos, open);
                    }
                    tankClick = null;
                    return Status.RUNNING;
                }
                if (terminalChoices != null && !ae && (ChestWindowSync.waiting(open)
                        || "cpw.mods.ironchest.ContainerIronChest".equals(open.getClass().getName())
                        && !ChestWindowSync.received(open))) {
                    return waitForTerminalSync(mc);
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    dispatchMove(mc);
                    return Status.RUNNING;
                }
                if (awaitingMoveVerify) {
                    int currentNow = countMatchingInPlayerAndCursor(mc, open);
                    if ((returnValid != null || terminalChoices != null && !ae) && (ClickReceipts.live().unsettled()
                            || !receivedReturn(mc, open, ae, pendingMovePlayerBefore - currentNow))) {
                        if (--pendingMoveSettleTicks > 0) return Status.RUNNING;
                        if (ambiguousTool && !ClickReceipts.live().unsettled() && mc.thePlayer.inventory.getItemStack() == null) {
                            // Two identical tools cannot be distinguished after automatic refill. Never repeat this return.
                            failureReason = itemKey.displayName + " 原槽仍有同一工具，箱内增加 1，可能自动补位。未记归仓 @" + targetPos;
                            com.gtnhrts.FailureLog.event(failureReason);
                            finishMove(0, false);
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        if (!ae && currentNow == pendingMovePlayerBefore && terminalMove != null
                                && terminalMove.depositUnmoved(open)) {
                            rejectedDestSlotNumbers.add(pendingMoveDstSlotNumber);
                            finishMove(0, false);
                            if (movedTotal == 0) attemptedReturn = false;
                            return Status.RUNNING;
                        }
                        if (terminalChoices != null) {
                            failureReason = RtsI18n.zhEn("存入后背包、原槽和目标槽数量未核对一致 ",
                                    "Could not verify inventory, source and destination counts at ") + targetPos;
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        throw new ClickReceipts.Hold("归仓尚未核对到相同的背包减少量和容器增加量，请核对后再继续");
                    }
                    if (pendingMoveSettleTicks > 0 && currentNow >= pendingMovePlayerBefore) {
                        pendingMoveSettleTicks--;
                        return Status.RUNNING;
                    }
                    if (returnValid == null && !ae && pendingMoveSettleTicks > 1
                            && (currentNow != pendingMovePlayerBefore - pendingMoveRequested || ClickReceipts.live().unsettled())) {
                        pendingMoveSettleTicks--;
                        return Status.RUNNING;
                    }
                    int actualMoved = PutSlotPolicy.computeVerifiedMovedCount(
                            pendingMovePlayerBefore, currentNow, pendingMoveRequested);
                    finishMove(actualMoved, ae);
                    if (ae) {
                        network.deposited(actualMoved);
                        if (remainingCount > 0) failureReason = RtsI18n.zhEn(
                                "ME 网络只确认存入 " + movedTotal + " 个，请检查容量与存入权限",
                                "ME confirmed " + movedTotal + " stored. Check capacity and permissions.");
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    if (actualMoved < pendingMoveRequested && pendingMoveDstSlotNumber >= 0) {
                        rejectedDestSlotNumbers.add(pendingMoveDstSlotNumber);
                    }
                    pendingMoveDstSlotNumber = -1;
                    pendingMoveRequested = 0;
                }
                if (remainingCount <= 0 || attempts >= 32) {
                    if (movedTotal == 0 && failureReason.isEmpty()) {
                        failureReason = "Container@" + targetPos + " did not accept " + itemKey.displayName;
                    }
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                List<Slot> playerSlots = new ArrayList<>();
                List<Slot> destSlots = new ArrayList<>();
                for (Object obj : open.inventorySlots) {
                    if (!(obj instanceof Slot)) continue;
                    Slot s = (Slot) obj;
                    if (ContainerSlotAdapter.isExcludedEquipmentSlot(s)) continue;
                    if (ContainerSlotAdapter.isPlayerInventorySlot(s)) {
                        playerSlots.add(s);
                    } else if (terminalChoices == null || ContainerSlotAdapter.isCountableStorageSlot(s)) {
                        destSlots.add(s);
                    }
                }
                if (terminalChoices != null && !ae && (playerSlots.isEmpty() || destSlots.isEmpty()))
                    return waitForTerminalSync(mc);
                if (syncTicks < 4 && playerSlots.stream().noneMatch(Slot::getHasStack)) {
                    syncTicks++;
                    return Status.RUNNING;
                }
                Slot src = null;
                for (Slot ps : playerSlots) {
                    if (terminalSlot >= 0 && (ps.getSlotIndex() != terminalSlot || exactCount(ps.getStack()) == 0)) continue;
                    if (ps.getHasStack() && ps.canTakeStack(mc.thePlayer)
                            && ItemKeyAdapter.stackMatches(ps.getStack(), itemKey)) {
                        src = ps;
                        break;
                    }
                }
                if (src == null) {
                    if (terminalChoices != null && !ae && !ChestWindowSync.received(open)
                            && ItemStack.areItemStacksEqual(terminalStack, mc.thePlayer.inventory.mainInventory[terminalSlot]))
                        return waitForTerminalSync(mc);
                    if (terminalChoices != null) {
                        failureReason = RtsI18n.zhEn("背包原槽物品已变化或未同步 ", "Source changed or not synchronized ")
                                + terminalSource();
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    if (movedTotal > 0) {
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    failureReason = "Missing item in inventory to insert: " + itemKey.displayName;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                ItemStack sample = src.getStack();
                if (terminalSlot >= 0 && (sample.stackSize != terminalStack.stackSize - movedTotal
                        || terminalChoices != null && (!src.canTakeStack(mc.thePlayer)
                        || !ItemStack.areItemStacksEqual(sample, mc.thePlayer.inventory.mainInventory[terminalSlot])))) {
                    failureReason = RtsI18n.zhEn("原槽物品已变化或不可取，已停止存入 ", "Source changed or locked. Deposit stopped. ")
                            + terminalSource();
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                // ME storage is not a physical slot. Never put items into the matrix or upgrade slots.
                if (ae) {
                    // ME shift-click deposits a full stack. Split the credited excess into an empty
                    // player slot first, leaving all pre-order items in place.
                    if (returnValid != null && sample.stackSize > remainingCount) {
                        for (Slot dest : playerSlots) {
                            int index = dest.getSlotIndex();
                            if (index < 9 || index >= 36 || dest.getHasStack() || !dest.isItemValid(sample)
                                    || dest.getSlotStackLimit() < remainingCount) continue;
                            clicker.enqueueStorageMove(open, src, dest, remainingCount);
                            terminalSlot = index;
                            terminalStack = sample.copy();
                            terminalStack.stackSize = remainingCount;
                            return Status.RUNNING;
                        }
                    }
                    if (sample.stackSize > remainingCount || !UnifiedStorageBridge.canShiftToMeNetwork(open, sample)) {
                        failureReason = RtsI18n.zhEn("无法安全整组存入 ME 网络", "Cannot safely store this stack in the ME network");
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    if (returnValid != null && !network.readyForReturn(mc, open, targetPos)) return Status.RUNNING;
                    if (!network.prepareDeposit(mc, open, targetPos, sample)) return Status.RUNNING;
                    if (returnValid != null) {
                        var before = UnifiedStorageBridge.readAe2Snapshot(mc, open);
                        if (!before.available()) return Status.RUNNING;
                        destinationBefore = networkCount(before);
                        networkRevision = before.inventoryRevision();
                        attemptedReturn = true;
                    }
                    pendingMovePlayerBefore = countMatchingInPlayerAndCursor(mc, open);
                    pendingMoveRequested = sample.stackSize;
                    pendingMoveSettleTicks = returnValid == null ? 20 : 80;
                    awaitingMoveVerify = true;
                    terminalConnection = mc.getNetHandler();
                    terminalMove = new StorageTransferBalance(open, null, sample, sample.stackSize, playerSlots, null);
                    clicker.enqueueShiftClick(open, src.slotNumber);
                    return Status.RUNNING;
                }
                TileEntity targetTe = mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z);
                // 干烧防爆硬性守卫（#62）：严禁向水量 < 500L 的格雷科技锅炉投入固体燃料！
                if (ItemKeyAdapter.getContainedFluid(sample) == null && isDryGtBoiler(open, targetTe)) {
                    if (syncTicks < 4) {
                        syncTicks++;
                        return Status.RUNNING;
                    }
                    failureReason = RtsI18n.zhEn(
                            "安全拦截：拒绝向缺水锅炉@" + targetPos + " (water<500L) 添加燃料，防止干烧注水爆炸！",
                            "Safety block: refused to fuel dry boiler @" + targetPos + " (water<500L) to prevent steam explosion!");
                    GtnhRtsMod.LOG.warn("[PutItem] {}", failureReason);
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                Slot dst;
                int limit = remainingCount;
                boolean storageTank = UnifiedStorageBridge.isGtDigitalTank(targetTe)
                        && ItemKeyAdapter.getContainedFluid(sample) != null;
                if (storageTank) {
                    var slots = ContainerSlotAdapter.inspect(open, null, targetTe);
                    if (returnValid != null || terminalSlot >= 0
                            || !com.gtnhrts.compat.GtStorageTank.matchesWindow(open, targetTe)) {
                        failureReason = RtsI18n.zhEn("无法核对储罐存液窗口", "Cannot verify tank deposit window");
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    tankClick = GtTankClick.put(mc, clicker, open, targetTe, slots, src, remainingCount);
                    if (tankClick != null) return Status.RUNNING;
                    var legacy = GtTankClick.legacyInput(open, targetTe, slots, sample, Integer.MAX_VALUE, true);
                    if (legacy == null || rejectedDestSlotNumbers.contains(legacy.slot().slotNumber)) {
                        if (++tankRetries <= 3) return Status.RUNNING;
                        failureReason = RtsI18n.zhEn("储罐没有可安全存入的空间", "No safe space in tank");
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    dst = legacy.slot();
                    limit = Math.min(limit, legacy.cells());
                } else dst = pickBestDestSlot(destSlots, sample, targetTe, rejectedDestSlotNumbers, originalSlot);
                if (dst == null && returnValid != null) {
                    // A solid order return must never fall through to filling a tank from the player's container.
                    failureReason = RtsI18n.zhEn("容器没有可用物品槽", "No writable item slot");
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (dst == null) {
                    if (terminalChoices != null) {
                        noTerminalSpace = true;
                        failureReason = RtsI18n.zhEn("箱内没有空位或可合并的物品槽 ",
                                "No writable empty or matching stack slot ") + terminalSource();
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    if (terminalSlot < 0 && !UnifiedStorageBridge.isGtDigitalTank(targetTe)
                            && ItemKeyAdapter.getContainedFluid(sample) != null) {
                        tankClick = GtTankClick.put(mc, clicker, open, targetTe,
                                ContainerSlotAdapter.inspect(open, null, targetTe), src, remainingCount, true);
                        if (tankClick != null) return Status.RUNNING;
                    }
                    if (movedTotal == 0) {
                        failureReason = "No valid destination slot in container@" + targetPos + " for " + itemKey.displayName;
                    }
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                int itemMaxStack = dst.getHasStack() ? dst.getStack().getMaxStackSize() : sample.getMaxStackSize();
                int curInDst = dst.getHasStack() ? dst.getStack().stackSize : 0;
                int move = PutSlotPolicy.computePlannedMoveCount(
                        limit, sample.stackSize, dst.getSlotStackLimit(), itemMaxStack, curInDst);
                if (move <= 0) {
                    rejectedDestSlotNumbers.add(dst.slotNumber);
                    attempts++;
                    return Status.RUNNING;
                }
                GtnhRtsMod.LOG.info("[PutItem] Moving {}x {} into container@{} (slot {} -> {})",
                        move, itemKey.displayName, targetPos, src.slotNumber, dst.slotNumber);
                pendingMoveDstSlotNumber = dst.slotNumber;
                returnedSlot = dst.getSlotIndex();
                pendingMoveRequested = move;
                pendingMovePlayerBefore = countMatchingInPlayerAndCursor(mc, open);
                pendingMoveSettleTicks = terminalSlot < 0 ? 3 : 40;
                if (terminalSlot >= 0) destinationBefore = exactCount(dst.getStack());
                if (returnValid != null) attemptedReturn = true;
                awaitingMoveVerify = true;
                terminalConnection = mc.getNetHandler();
                if (terminalSlot >= 0) StationRegistry.get().pendingStorageMove(targetPos, sample);
                terminalMove = new StorageTransferBalance(open, targetTe, sample, move, playerSlots, destSlots);
                clicker.enqueueDeposit(open, src, dst, move);
                dispatchMove(mc);
                attempts++;
                return Status.RUNNING;
            }

            case CLOSING: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (aeWindow != null && (open != aeWindow || !network.matches(mc, open, targetPos))) {
                    StationRegistry.get().invalidateAe2Snapshot(targetPos);
                    failureReason = RtsI18n.zhEn("存仓结束前终端发生变化", "Terminal changed before deposit settled");
                    return Status.FAILED;
                }
                if (open != null) {
                    if (terminalWindowChanged(mc, open)) return terminalResult();
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    WorldStation ws = StationRegistry.get().getStationAt(targetPos);
                    if (aeWindow != null) {
                        if (!network.observe(mc, open, targetPos)) return Status.RUNNING;
                    } else if (!awaitingMoveVerify && ws != null && ws.type == StationType.STORAGE) {
                        StationRegistry.get().recordOpenStorageContainer(targetPos, open);
                    }
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                if (noTerminalSpace && tryAnotherStorage(mc, false)) return Status.RUNNING;
                if (terminalSlot >= 0) return terminalResult();
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    private void finishMove(int amount, boolean ae) {
        awaitingMoveVerify = false;
        terminalMove = null;
        if (amount <= 0) return;
        // 订单归仓由 OrderStorageReturns 在核对整笔后记录，不能在这里重复计入。
        if (returnValid == null) {
            var station = StationRegistry.get().getStationAt(targetPos);
            if (terminalChoices != null || ae || station != null && station.type == StationType.STORAGE) {
                StationRegistry.get().rememberMove(targetPos, itemKey, amount, false);
                ItemMovements.move(ItemMovements.Action.STORE, itemKey, amount,
                        ItemMovements.bag(terminalSlot), ItemMovements.at(targetPos, ae ? -1 : returnedSlot));
            } else ItemMovements.machine(ItemMovements.Action.LOAD, itemKey, amount, true, targetPos, returnedSlot, -1);
        }
        movedTotal += amount;
        remainingCount = Math.max(0, remainingCount - amount);
    }

    private void creditNetworkFluid(int stored) {
        if (stored <= 0) return;
        StationRegistry.get().rememberMove(targetPos, aeFluid.fluid(), stored, false);
        ItemMovements.move(ItemMovements.Action.STORE, aeFluid.fluid(), stored,
                ItemMovements.bag(terminalSlot), ItemMovements.at(targetPos, -1));
        if (aeFluid.failure().isEmpty()) {
            movedTotal = 1;
            remainingCount = 0;
        }
    }

    /** 只核销原窗动作。已确认的分次归仓交给订单按余量另选目的地。 */
    @Override public boolean tryAcceptBeforeWindowLoss(Minecraft mc) { return tryReconcileWindowLoss(mc); }

    public boolean tryReconcileWindowLoss(Minecraft mc) {
        if (HeadlessContainerHelper.getOpenServerContainer(mc) != null
                || mc.thePlayer.inventory.getItemStack() != null) return false;
        if (ClickReceipts.live().unsettled() && (returnWindow == null || !ClickReceipts.live().owns(returnWindow)
                || !ClickReceipts.live().allAcceptedOnSameConnection(mc.getNetHandler()))) return false;
        if (tankClick != null) {
            int stored = tankClick.afterClose(mc);
            if (stored == 0 && tankClick.hasSentFluidClick()) return false;
            if (stored > 0) creditTank(stored);
            tankClick = null;
            clicker.clear();
            if (phase != Phase.CLOSING && remainingCount > 0 && ++tankRetries <= 3) {
                phase = Phase.WALK_AND_OPEN;
                walkAction = new WalkAndOpenAction(targetPos, "Container@" + targetPos);
            } else phase = Phase.CLOSING;
            return true;
        }
        if (aeFluid != null) {
            int stored = aeFluid.afterClose(mc);
            if (stored < 0) return false;
            creditNetworkFluid(stored);
            failureReason = aeFluid.failure();
            aeFluid = null;
            clicker.clear();
            phase = Phase.TERMINAL_CLOSED;
            return true;
        }
        if (!awaitingMoveVerify || terminalMove == null || terminalConnection == null
                || terminalConnection != mc.getNetHandler()) return false;
        int amount = terminalMove.afterClose(mc, true);
        if (amount < 0 || amount > pendingMoveRequested) return false;
        var bag = mc.thePlayer.inventory;
        if (terminalSlot < 0) {
            clicker.clear();
            finishMove(amount, aeWindow != null);
            if (remainingCount > 0 && aeWindow == null && attempts < 32 && ++itemReopens <= 3) {
                rejectedDestSlotNumbers.clear();
                walkAction = new WalkAndOpenAction(targetPos, "Container@" + targetPos);
                phase = Phase.WALK_AND_OPEN;
            } else {
                aeWindow = null;
                if (remainingCount > 0) failureReason = RtsI18n.zhEn("未能全部存入", "Could not store all items");
                phase = Phase.CLOSING;
            }
            return true;
        }
        if (pendingMovePlayerBefore - MachineTransfer.carried(bag, terminalStack) != amount) return false;
        var source = bag.mainInventory[terminalSlot];
        int left = terminalStack.stackSize - movedTotal - amount;
        if (left == 0 ? source != null : exactCount(source) != left) return false;
        clicker.clear();
        finishMove(amount, aeWindow != null);
        if (amount == 0 && movedTotal == 0) attemptedReturn = false;
        phase = Phase.TERMINAL_CLOSED;
        return true;
    }

    private void dispatchMove(Minecraft mc) {
        if (terminalMove == null) clicker.tick(mc);
        else terminalMove.dispatch(mc, clicker, true);
    }

    private boolean terminalWindowChanged(Minecraft mc, Container open) {
        return terminalChoices != null && (open == null || open != returnWindow || open.windowId != returnWindowId
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc));
    }

    private String terminalSource() {
        var liquid = ItemKeyAdapter.getContainedFluid(terminalStack);
        return "bag[" + terminalSlot + "] " + itemKey.registryId
                + (liquid == null ? "" : " " + liquid.amount + " L") + " @" + targetPos;
    }

    private Status waitForTerminalSync(Minecraft mc) {
        if (++syncTicks < 40) return Status.RUNNING;
        failureReason = RtsI18n.zhEn("存入前箱子尚未同步 ", "Chest not synchronized at ") + terminalSource();
        return tryAnotherStorage(mc, true) ? Status.RUNNING : Status.FAILED;
    }

    // 原槽余量、已确认的存入数均吻合才可换箱。没有其他候选时原箱只重开一次。
    private boolean tryAnotherStorage(Minecraft mc, boolean allowReopen) {
        if (awaitingMoveVerify || (attempts != 0 || clicker.dispatchCount() != 0)
                && movedTotal == 0 && phase != Phase.TERMINAL_CLOSED
                || ClickReceipts.live().unsettled() || HeadlessContainerHelper.shouldYieldContainerActions(mc)
                || mc.thePlayer.inventory.getItemStack() != null || aeWindow != null) return false;
        if (allowReopen && HeadlessContainerHelper.getOpenServerContainer(mc) != null)
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        if (HeadlessContainerHelper.getOpenServerContainer(mc) != null) return false;
        var remainder = terminalStack.copy();
        remainder.stackSize -= movedTotal;
        if (remainder.stackSize <= 0 || !ItemStack.areItemStacksEqual(remainder, mc.thePlayer.inventory.mainInventory[terminalSlot])) {
            failureReason = RtsI18n.zhEn("换箱前背包原槽已变化 ", "Source changed before switching storage ") + terminalSource();
            return false;
        }
        var registry = StationRegistry.get();
        var feet = com.gtnhrts.navigation.control.InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        terminalChoices.removeIf(candidate -> {
            var pos = candidate.pos;
            if (pos.equals(targetPos) || !registry.acceptsTerminalDeposit(pos, feet)
                    || registry.isAutomationBufferStorage(mc.theWorld, pos)) return true;
            if (WorldStation.AE2_WIRELESS_POS.equals(pos)) return false;
            var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            return FunctionalDrawer.isDrawer(tile) ? FunctionalDrawer.destination(tile, terminalStack) == null
                    : tile == null || UnifiedStorageBridge.isRestrictedNonDepositTile(tile);
        });
        var next = StorageSelector.selectBestDeposit(terminalChoices, feet, 1);
        if (next == null) {
            if (!allowReopen || reopenedTerminal) return false;
            reopenedTerminal = true;
            next = targetPos;
        }
        com.gtnhrts.FailureLog.event(failureReason + " -> " + next);
        targetPos = next;
        rejectedDestSlotNumbers.clear();
        walkAction = WalkAndOpenAction.storage(next, "Container@" + next, null);
        walkAction.reservePlayerSlot(terminalSlot);
        returnWindow = null;
        syncTicks = 0;
        noTerminalSpace = false;
        failureReason = "";
        phase = Phase.WALK_AND_OPEN;
        return true;
    }

    private Status terminalResult() {
        if (remainingCount == 0) return Status.DONE;
        if (!failureReason.isEmpty()) return Status.FAILED;
        failureReason = RtsI18n.zhEn("仅确认存入 " + movedTotal + "/" + terminalStack.stackSize + " 个，请检查背包和箱子",
                "Confirmed " + movedTotal + "/" + terminalStack.stackSize + " stored. Check inventory and chest.");
        return Status.FAILED;
    }

    private static boolean isDryGtBoiler(Container open, TileEntity clientTe) {
        try {
            if (!(clientTe instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity)) {
                return false;
            }
            Object mte = ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) clientTe).getMetaTileEntity();
            if (mte == null || !mte.getClass().getSimpleName().startsWith("MTEBoiler")) {
                return false;
            }
            List<com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler> handlers = FluidGuiHelper.findFluidHandlers(open);
            if (handlers != null && !handlers.isEmpty()) {
                int syncedWater = 0;
                for (com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler h : handlers) {
                    net.minecraftforge.fluids.FluidStack cur = h.getValue();
                    if (cur != null && cur.getFluid() != null && cur.amount > 0) {
                        String fn = cur.getFluid().getName();
                        if (fn != null && fn.toLowerCase().contains("water")) {
                            syncedWater += cur.amount;
                        }
                    }
                }
                return syncedWater < 500;
            }
            int water = GtMachineInspector.readBoilerWaterAmount(mte);
            return water < 500;
        } catch (Throwable ignored) {}
        return false;
    }

    /** 统计当前打开容器的玩家背包区域及鼠标光标中与 {@code itemKey} 匹配的物品总件数（用于核验真实转移量，FIX-061）。 */
    private int countMatchingInPlayerAndCursor(Minecraft mc, Container open) {
        if (terminalSlot >= 0) return MachineTransfer.carried(mc.thePlayer.inventory, terminalStack);
        int sum = 0;
        if (open != null && open.inventorySlots != null) {
            for (Object obj : open.inventorySlots) {
                if (!(obj instanceof Slot)) continue;
                Slot s = (Slot) obj;
                if (ContainerSlotAdapter.isExcludedEquipmentSlot(s)) continue;
                if (!ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
                ItemStack st = s.getStack();
                if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, itemKey)) {
                    sum += st.stackSize;
                }
            }
        }
        ItemStack cursor = (mc != null && mc.thePlayer != null && mc.thePlayer.inventory != null)
                ? mc.thePlayer.inventory.getItemStack()
                : null;
        if (cursor != null && cursor.stackSize > 0 && ItemKeyAdapter.stackMatches(cursor, itemKey)) {
            sum += cursor.stackSize;
        }
        return sum;
    }

    static Slot pickBestDestSlot(List<Slot> destSlots, ItemStack sample, TileEntity te,
                                 Set<Integer> rejectedSlotNumbers, int originalSlot) {
        // 对于格雷科技锅炉，优先投入 2 号燃料槽！
        boolean isGtBoiler = false;
        if (te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
            Object mte = ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) te).getMetaTileEntity();
            if (mte != null && mte.getClass().getName().contains("Boiler")) {
                isGtBoiler = true;
            }
        }
        boolean isFluidContainer = ItemKeyAdapter.getContainedFluid(sample) != null
                || ItemKeyAdapter.isEmptyFluidContainer(sample);
        if (isGtBoiler) {
            // 流体容器（水桶 / 装水陶桶 / 水单元）放入 0 号加水槽；燃料则放入 2 号槽！
            int preferredSlot = isFluidContainer ? 0 : 2;
            for (Slot s : destSlots) {
                if (rejectedSlotNumbers != null && rejectedSlotNumbers.contains(s.slotNumber)) continue;
                if (s.getSlotIndex() == preferredSlot && canInsertInto(s, sample, isFluidContainer)) {
                    return s;
                }
            }
        }
        if (originalSlot >= 0) {
            for (Slot s : destSlots) {
                if (s.getSlotIndex() != originalSlot || !ContainerSlotAdapter.isOrdinaryStorageSlot(s)
                        || rejectedSlotNumbers != null && rejectedSlotNumbers.contains(s.slotNumber)) continue;
                if (canInsertInto(s, sample, isFluidContainer)) return s;
            }
        }
        Slot empty = null;
        for (Slot s : destSlots) {
            if (rejectedSlotNumbers != null && rejectedSlotNumbers.contains(s.slotNumber)) continue;
            if (!canInsertInto(s, sample, isFluidContainer)) continue;
            if (s.getHasStack()) {
                return s; // 优先与目标容器中仍有剩余容量的同种物品合并堆叠
            }
            if (empty == null) empty = s;
        }
        return empty;
    }

    private static boolean canInsertInto(Slot s, ItemStack sample, boolean sampleIsFluidContainer) {
        if (s == null || sample == null) return false;
        if (s.getSlotStackLimit() <= 0) return false;
        if (isElectricDischargeSlotBlockedForFluid(s, sampleIsFluidContainer)) return false;
        if (!s.isItemValid(sample)) return false;
        if (!s.getHasStack()) return true;
        ItemStack cur = s.getStack();
        return cur.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(cur, sample)
                && PutSlotPolicy.computeRemainingSlotSpace(
                        s.getSlotStackLimit(), cur.getMaxStackSize(), cur.stackSize) > 0;
    }

    /** 反射读取 Galacticraft {@code SlotSpecific} 等专用槽允许的类型列表，拦截流体容器误入纯电力充放电槽（BUG-059）。 */
    private static boolean isElectricDischargeSlotBlockedForFluid(Slot s, boolean sampleIsFluidContainer) {
        if (!sampleIsFluidContainer || s == null) return false;
        String clsName = s.getClass().getName();
        boolean inverted = false;
        List<String> validClassNames = Collections.emptyList();
        if (clsName.contains("SlotSpecific")) {
            try {
                Field invF = com.gtnhrts.world.GtMachineInspector.ReflectionCache.findField(s.getClass(), "isInverted");
                if (invF != null) {
                    inverted = invF.getBoolean(s);
                }
                Field clsF = com.gtnhrts.world.GtMachineInspector.ReflectionCache.findField(s.getClass(), "validClasses");
                if (clsF != null) {
                    Object raw = clsF.get(s);
                    if (raw instanceof Class<?>[]) {
                        Class<?>[] arr = (Class<?>[]) raw;
                        validClassNames = new ArrayList<>(arr.length);
                        for (Class<?> c : arr) {
                            if (c != null) validClassNames.add(c.getName());
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return PutSlotPolicy.shouldSkipElectricDischargeSlotForFluidContainer(
                true, clsName, inverted, validClassNames);
    }

    @Override
    public String getStatusText() {
        if (fluidRecheck != null) return fluidRecheck.status();
        if (drain != null) return (drainDrawer ? RtsI18n.zhEn("正在向抽屉存入 ", "Storing in drawer · ")
                : RtsI18n.zhEn("正在向 ME 存入 ", "Storing in ME · "))
                + itemKey.displayName + " " + drain.amount() + " mB";
        if (WorldStation.AE2_WIRELESS_POS.equals(targetPos))
            return RtsI18n.zhEn("正在通过无线终端存入 ", "Storing via wireless terminal · ") + itemKey.displayName;
        return RtsI18n.zhEn(
                "装填 " + itemKey.displayName + " -> @" + targetPos + " (已放入 " + movedTotal + ")",
                "Loading " + itemKey.displayName + " -> @" + targetPos + " (inserted " + movedTotal + ")");
    }

    public String completionText() {
        if (drain == null) return RtsI18n.zhEn("装填完成", "Loading complete");
        return (drainDrawer ? RtsI18n.zhEn("已向抽屉存入 ", "Stored in drawer · ")
                : RtsI18n.zhEn("已向 ME 存入 ", "Stored in ME · ")) + itemKey.displayName + " " + drain.amount() + " mB";
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (fluidRecheck != null) fluidRecheck.cancel(mc);
        if (drawer != null) drawer.cancel(mc);
        walkAction.cancel(mc);
        clicker.clear();
        HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
