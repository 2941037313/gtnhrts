package com.gtnhrts.production.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.FunctionalDrawer;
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
            return playerDecrease > 0 && playerDecrease <= requested
                    && playerDecrease == slotDecrease && playerDecrease == storageIncrease;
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
        CLOSING
    }

    private final BlockPos3 targetPos;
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
        var action = new PutItemAction(pos, exchange.fluid(), stack, slot);
        action.drain = exchange;
        action.drainDrawer = drawer;
        action.remainingCount = 1;
        return action;
    }

    public PutItemAction(BlockPos3 pos, ItemKey item, ItemStack stack, int slot) {
        this(pos, item, stack.stackSize);
        terminalSlot = slot;
        terminalStack = stack.copy();
        walkAction.reservePlayerSlot(slot);
    }

    /** Order returns move at most the credited portion of one specific stack. Never retry an uncertain click. */
    public static PutItemAction orderReturn(BlockPos3 pos, ItemKey key, ItemStack stack, int slot, int count,
                                             java.util.function.BooleanSupplier valid) {
        if (count <= 0 || count > stack.stackSize) throw new IllegalArgumentException("Invalid order return count");
        var action = new PutItemAction(pos, key, stack, slot);
        action.returnValid = java.util.Objects.requireNonNull(valid);
        action.remainingCount = count;
        return action;
    }

    private java.util.function.BooleanSupplier returnValid;
    private Container returnWindow;
    private int returnWindowId;
    private long destinationBefore, networkRevision;
    private boolean attemptedReturn;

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
        int slotDecrease = terminalStack.stackSize - movedTotal - exactCount(mc.thePlayer.inventory.mainInventory[terminalSlot]);
        boolean confirmed = PutSlotPolicy.confirmedReturn(pendingMoveRequested, decrease, slotDecrease, increase);
        if (!confirmed && pendingMoveSettleTicks == 1) {
            com.gtnhrts.FailureLog.event("归仓核对 " + itemKey.displayName + " 预期=" + pendingMoveRequested
                    + " 背包减少=" + decrease + " 原槽减少=" + slotDecrease + " 仓库增加=" + increase);
        }
        return confirmed;
    }
    private final ItemKey itemKey;
    private int remainingCount;
    private GtTankClick tankClick;
    private final WalkAndOpenAction walkAction;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private Phase phase = Phase.WALK_AND_OPEN;
    private int syncTicks;
    private int movedTotal;
    private int attempts;
    private com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler pendingFluidTank;
    private int pendingFluidReturnSlot = -1;
    private boolean pendingFluidBatch;
    private int pendingFluidStep;
    private int pendingFluidRequestedCount;
    private int pendingFluidPlayerBefore;
    private int pendingFluidTankBeforeMb;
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
        this.targetPos = targetPos;
        this.itemKey = itemKey;
        this.remainingCount = Math.max(1, count);
        this.walkAction = new WalkAndOpenAction(targetPos, "Container@" + targetPos);
    }

    @Override
    public Status tick(Minecraft mc) {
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
            } else if (FunctionalDrawer.isDrawer(host))
                drawer = new FunctionalDrawerAction(mc, targetPos, host, itemKey, remainingCount, terminalSlot, terminalStack, clicker);
        }
        if (drawer != null) {
            Status result = drawer.tick(mc);
            if (returnValid != null && drawer.pending()) attemptedReturn = true;
            failureReason = drawer.failure();
            return result;
        }
        if (!StorageAccessConfig.get().canPutDirectly(targetPos)
                || drain != null && StationRegistry.get().isAutomationBufferStorage(mc.theWorld, targetPos)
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
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    Container opened = HeadlessContainerHelper.getOpenServerContainer(mc);
                    if (returnValid != null && opened != null) {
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
                if (open == null) {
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
                    if (failureReason.isEmpty()) {
                        movedTotal = 1;
                        remainingCount = 0;
                    }
                    aeFluid = null;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (tankClick != null) {
                    int stored = tankClick.advance(mc, open,
                            mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z), clicker);
                    if (stored == 0) return Status.RUNNING;
                    if (stored == GtTankClick.RETRY_SPLIT) {
                        tankClick = null;
                        return Status.RUNNING;
                    }
                    if (stored < 0) phase = Phase.CLOSING;
                    else {
                        movedTotal += tankClick.cellCount();
                        remainingCount -= tankClick.cellCount();
                        com.gtnhrts.world.StationRegistry.get().recordOpenStorageContainer(targetPos, open);
                    }
                    tankClick = null;
                    return Status.RUNNING;
                }
                // Bug #111：按 tick 节拍推进的 ModularUI 流体槽倾倒状态机（拿起单元 -> 等待光标同步 -> 点击流体槽 -> 放回空容器 -> 实测核验）
                if (pendingFluidTank != null) {
                    if (!clicker.isIdle()) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    if (pendingFluidStep == 0) {
                        if (mc.thePlayer.inventory.getItemStack() == null && attempts < 10) {
                            attempts++;
                            return Status.RUNNING;
                        }
                        if (mc.thePlayer.inventory.getItemStack() != null) {
                            FluidGuiHelper.clickFluidSlot(pendingFluidTank, pendingFluidBatch);
                        }
                        pendingFluidStep = 1;
                        return Status.RUNNING;
                    }
                    if (pendingFluidStep == 1) {
                        // 等待 2 tick 让服务端完成流体同步，随后将剩余或已排空的流体容器放回玩家背包
                        pendingFluidStep = 2;
                        return Status.RUNNING;
                    }
                    if (pendingFluidStep == 2) {
                        if (mc.thePlayer.inventory.getItemStack() != null && pendingFluidReturnSlot >= 0) {
                            clicker.enqueueLeftClick(open, pendingFluidReturnSlot);
                        }
                        pendingFluidStep = 3;
                        pendingMoveSettleTicks = 2;
                        return Status.RUNNING;
                    }
                    if (pendingMoveSettleTicks > 0) {
                        pendingMoveSettleTicks--;
                        return Status.RUNNING;
                    }
                    int playerAfter = countMatchingInPlayerAndCursor(mc, open);
                    int verifiedByInv = PutSlotPolicy.computeVerifiedMovedCount(
                            pendingFluidPlayerBefore, playerAfter, pendingFluidRequestedCount);
                    int tankAfterMb = (pendingFluidTank.getValue() != null) ? pendingFluidTank.getValue().amount : 0;
                    int verifiedMoved = verifiedByInv > 0
                            ? verifiedByInv
                            : (tankAfterMb > pendingFluidTankBeforeMb ? Math.min(pendingFluidRequestedCount, 1) : 0);
                    if (verifiedMoved > 0) {
                        movedTotal += verifiedMoved;
                        remainingCount = Math.max(0, remainingCount - verifiedMoved);
                    } else if (movedTotal == 0 && attempts >= 4) {
                        failureReason = "Fluid tank in container@" + targetPos + " could not accept " + itemKey.displayName;
                        pendingFluidTank = null;
                        pendingFluidReturnSlot = -1;
                        pendingFluidStep = 0;
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    pendingFluidTank = null;
                    pendingFluidReturnSlot = -1;
                    pendingFluidStep = 0;
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (awaitingMoveVerify) {
                    int currentNow = countMatchingInPlayerAndCursor(mc, open);
                    if (returnValid != null && (ClickReceipts.live().unsettled()
                            || !receivedReturn(mc, open, ae, pendingMovePlayerBefore - currentNow))) {
                        if (--pendingMoveSettleTicks > 0) return Status.RUNNING;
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
                    awaitingMoveVerify = false;
                    int actualMoved = PutSlotPolicy.computeVerifiedMovedCount(
                            pendingMovePlayerBefore, currentNow, pendingMoveRequested);
                    if (actualMoved > 0) {
                        movedTotal += actualMoved;
                        remainingCount = Math.max(0, remainingCount - actualMoved);
                    }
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
                    } else {
                        destSlots.add(s);
                    }
                }
                if (syncTicks < 4 && playerSlots.stream().noneMatch(Slot::getHasStack)) {
                    syncTicks++;
                    return Status.RUNNING;
                }
                Slot src = null;
                for (Slot ps : playerSlots) {
                    if (terminalSlot >= 0 && (ps.getSlotIndex() != terminalSlot || exactCount(ps.getStack()) == 0)) continue;
                    if (ps.getHasStack() && ItemKeyAdapter.stackMatches(ps.getStack(), itemKey)) {
                        src = ps;
                        break;
                    }
                }
                if (src == null) {
                    if (movedTotal > 0) {
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    failureReason = "Missing item in inventory to insert: " + itemKey.displayName;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                ItemStack sample = src.getStack();
                if (returnValid != null && sample.stackSize != terminalStack.stackSize - movedTotal) {
                    failureReason = RtsI18n.zhEn("原槽数量变化，已停止归仓", "Stack changed. Return stopped.");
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
                if (returnValid == null && terminalSlot < 0 && UnifiedStorageBridge.isGtDigitalTank(targetTe)
                        && com.gtnhrts.compat.GtStorageTank.matchesWindow(open, targetTe)
                        && ItemKeyAdapter.getContainedFluid(sample) != null) {
                    tankClick = GtTankClick.put(mc, clicker, open, targetTe,
                            ContainerSlotAdapter.inspect(open, null, targetTe), src, remainingCount);
                    if (tankClick != null) return Status.RUNNING;
                }
                Slot dst = pickBestDestSlot(destSlots, sample, targetTe, rejectedDestSlotNumbers);
                if (dst == null && returnValid != null) {
                    // A solid order return must never fall through to filling a tank from the player's container.
                    failureReason = RtsI18n.zhEn("容器没有可用物品槽", "No writable item slot");
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (dst == null) {
                    // Bug #111：GT5u ModularUI 的发电机 / 储罐 / 流体仓暴露的是 FluidSlotSyncHandler 而非普通物品 Slot！
                    // 若玩家手持流体容器（GT 单元 / 通用流体单元 UFC / 桶），直接倾倒进流体同步槽！
                    net.minecraftforge.fluids.FluidStack contained = ItemKeyAdapter.getContainedFluid(sample);
                    if (terminalSlot < 0 && contained != null && contained.getFluid() != null) {
                        com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler tank =
                                FluidGuiHelper.findInputTankFor(open, contained.getFluid().getName());
                        if (tank == null) {
                            List<com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler> all = FluidGuiHelper.findFluidHandlers(open);
                            if (all != null && !all.isEmpty()) tank = all.get(0);
                        }
                        if (tank != null) {
                            boolean batchAll = sample.stackSize <= remainingCount;
                            int pourCount = batchAll ? sample.stackSize : 1;
                            GtnhRtsMod.LOG.info("[PutItem] Pouring {}x {} (batch={}) into ModularUI fluid slot of container@{}",
                                    pourCount, itemKey.displayName, batchAll, targetPos);
                            pendingFluidRequestedCount = pourCount;
                            pendingFluidPlayerBefore = countMatchingInPlayerAndCursor(mc, open);
                            pendingFluidTankBeforeMb = (tank.getValue() != null) ? tank.getValue().amount : 0;
                            clicker.enqueueLeftClick(open, src.slotNumber);
                            pendingFluidTank = tank;
                            pendingFluidReturnSlot = src.slotNumber;
                            pendingFluidBatch = batchAll;
                            pendingFluidStep = 0;
                            attempts++;
                            return Status.RUNNING;
                        }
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
                        remainingCount, sample.stackSize, dst.getSlotStackLimit(), itemMaxStack, curInDst);
                if (move <= 0) {
                    rejectedDestSlotNumbers.add(dst.slotNumber);
                    attempts++;
                    return Status.RUNNING;
                }
                GtnhRtsMod.LOG.info("[PutItem] Moving {}x {} into container@{} (slot {} -> {})",
                        move, itemKey.displayName, targetPos, src.slotNumber, dst.slotNumber);
                pendingMoveDstSlotNumber = dst.slotNumber;
                pendingMoveRequested = move;
                pendingMovePlayerBefore = countMatchingInPlayerAndCursor(mc, open);
                pendingMoveSettleTicks = returnValid == null ? 3 : 40;
                if (returnValid != null) {
                    destinationBefore = exactCount(dst.getStack());
                    attemptedReturn = true;
                }
                awaitingMoveVerify = true;
                clicker.enqueueDeposit(open, src, dst, move);
                clicker.tick(mc);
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
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    WorldStation ws = StationRegistry.get().getStationAt(targetPos);
                    if (aeWindow != null) {
                        if (!network.observe(mc, open, targetPos)) return Status.RUNNING;
                    } else if (ws != null && ws.type == StationType.STORAGE) {
                        StationRegistry.get().recordOpenStorageContainer(targetPos, open);
                    }
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                if (terminalSlot >= 0) return terminalResult();
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    private Status terminalResult() {
        if (remainingCount == 0) return Status.DONE;
        if (aeWindow != null && !failureReason.isEmpty()) return Status.FAILED;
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
        if (returnValid != null) return MachineTransfer.carried(mc.thePlayer.inventory, terminalStack);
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

    private static Slot pickBestDestSlot(List<Slot> destSlots,
                                         ItemStack sample,
                                         TileEntity te,
                                         Set<Integer> rejectedSlotNumbers) {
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
