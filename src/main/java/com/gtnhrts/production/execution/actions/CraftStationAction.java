package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ProductionInventory;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.nei.NeiCraftingOverlayHelper;
import com.gtnhrts.compat.nei.NeiBookmarkCraft;
import com.gtnhrts.interaction.IInteractionSession;
import com.gtnhrts.interaction.InteractionFailure;
import com.gtnhrts.interaction.InteractionResult;
import com.gtnhrts.interaction.open.IBlockOpener;
import com.gtnhrts.interaction.session.ContainerInteractionScript;
import com.gtnhrts.interaction.session.ContainerInteractionSession;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.CursorReturn;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.window.InventoryReturnSync;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 执行工作台（3x3 原版工作台 / 匠魂工作站）或玩家背包 2x2 随身合成工序。
 * 自动处理矿辞（OreDictionary）匹配，并在关闭 GUI 前将格雷科技非消耗合成工具（锤 / 锉刀 / 扳手等）
 * 安全收回玩家背包，防止工具遗留在合成格中。
 */
public final class CraftStationAction implements IExecutionStep {
    /**
     * 可无头测试的纯 Java 合成批量上限与产物收取安全规则（零 Minecraft 导入）。
     * 确保 NEI 自动填格或手动填格绝不会敲碎低耐久的 GT 工具、绝不会在合成不可堆叠/小堆叠产物时撑爆玩家背包，
     * 也绝不会在输出槽 {@code craftResultSlot} 仍残留未取走产物时误增 {@code batchesCompleted}。
     */
    public static final class BatchSafetyPolicy {
        private BatchSafetyPolicy() {}

        static boolean canReopenBeforeResultClick(int beforeCount, int settleTicks, boolean clicksIdle) {
            // 点击过的结果必须先走库存核对，直接重放可能多做一批。
            return beforeCount < 0 && settleTicks == 0 && clicksIdle;
        }

        static boolean canFetchReplacement(int completed, int lastFetchBatch) {
            return completed > 0 && completed != lastFetchBatch;
        }

        public static int computeMaxOutputBatchesFitInPlayerSlots(int emptyPlayerSlots,
                                                                  int mergeableItemSpace,
                                                                  int outputMaxStackSize,
                                                                  int primaryOutputCount) {
            int maxStack = Math.max(1, outputMaxStackSize);
            int perBatch = Math.max(1, primaryOutputCount);
            long totalItemSpace = (long) Math.max(0, emptyPlayerSlots) * maxStack
                    + Math.max(0, mergeableItemSpace);
            long batches = totalItemSpace / perBatch;
            if (batches > 64L) return 64;
            return (int) Math.max(0L, batches);
        }

        public static int computeSafeBatchCap(int remainingBatches,
                                              int maxSafeToolBatches,
                                              int maxOutputBatchesFit,
                                              boolean gridFillFreesAtLeastOnePlayerSlot) {
            if (remainingBatches <= 0 || maxSafeToolBatches <= 0) return 0;
            int rem = Math.min(64, remainingBatches);
            int toolCap = maxSafeToolBatches;
            int fitCap = maxOutputBatchesFit > 0
                    ? maxOutputBatchesFit
                    : (gridFillFreesAtLeastOnePlayerSlot ? 1 : 0);
            if (fitCap <= 0) {
                return 0;
            }
            return Math.max(1, Math.min(rem, Math.min(toolCap, fitCap)));
        }

        static boolean waitForInventorySync(boolean inventoryGrid, int ticksLeft, int gainedItems,
                                            int perBatch, int remainingBatches, int expectedBatches) {
            if (ticksLeft <= 0) return false;
            long batchSize = Math.max(1, perBatch);
            // 一次 Shift 取出的多批产物可能分几次同步到背包，不能把第一批当作整次结果。
            int expected = Math.max(1, Math.min(remainingBatches, expectedBatches));
            if (gainedItems < batchSize * expected) return true;
            // 末批还要防止客户端预测的数量先于服务端确认到达。
            return (inventoryGrid || expected > 1) && gainedItems >= batchSize * remainingBatches;
        }

        public static final int UNCONFIRMED = -1;

        /** 仅做整批换算。取货一经派发，调用方始终禁止零入账重试。 */
        public static int resolveCompletedBatches(int gainedItems, int primaryOutputCount,
                                                   boolean canRetrySameResult) {
            if (gainedItems <= 0) return canRetrySameResult ? 0 : UNCONFIRMED;
            int perBatch = Math.max(1, primaryOutputCount);
            return gainedItems % perBatch == 0 ? gainedItems / perBatch : UNCONFIRMED;
        }

        /**
         * 背包 2x2 合成（{@code station == null}，{@code windowId == 0}）开始前必须确保服务端没有残留打开的外部容器
         * （{@code windowId != 0}），否则 {@code NetHandlerPlayServer.processClickWindow} 会拒绝 {@code windowId == 0} 点击包，
         * 进而无法触发 {@code SlotCrafting.onPickupFromSlot} 与 BetterQuesting {@code bq_standard:crafting} 完成事件。
         */
        public static boolean requiresClosingOpenServerContainerForInv2x2(boolean isInv2x2Stage,
                                                                          boolean serverContainerCurrentlyOpen) {
            return isInv2x2Stage && serverContainerCurrentlyOpen;
        }

        /**
         * 非电动 GT 工具（如锻造锤、研钵、锉刀等）在容器合成时留在原合成格内并按确定性损耗扣耐久，
         * 可以安全使用 Shift 批量合成（上限由 {@code grid.toolUses()} 与 {@code safeBatchCap} 约束）。
         * 仅对电动 GT 工具（可能因电量/模式切换提前失效）或会离开合成格的工具回退到逐批左键取货。
         */
        public static boolean requiresSinglePickupForTool(boolean hasGtWear,
                                                          boolean electricGtTool,
                                                          boolean leavesCraftingGrid) {
            return hasGtWear && (electricGtTool || leavesCraftingGrid);
        }

        /** GT 工具在本批合成恰好耗尽其剩余可用次数时允许自然碎裂消失。 */
        public static boolean mayGtToolBreakOnBatch(boolean hasGtWear, int toolUses, int batchLimit) {
            return hasGtWear && toolUses > 0 && batchLimit >= toolUses;
        }
    }

    private enum Phase {
        CLEAR_GRID,
        FILL_GRID,
        TAKE_RESULT,
        CLEANUP_GRID,
        CLOSING
    }

    private final ProductionPlan.PlannedStage stage;
    private final WorldStation station; // null 表示使用玩家背包自带的 2x2 合成格
    private BlockPos3 nextTargetHint;
    private WalkAndOpenAction walkAction;
    private ContainerInteractionSession session;
    private int gridReopens;
    private int resultSlot = -1;
    private boolean checkingLostResult;
    private int missingToolTicks;
    private int replacementAtBatch = -1;
    private IngredientSpec missingTool;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private final boolean reuseAlreadyOpen;
    private boolean keepOpenOnDone;

    private Phase phase = Phase.CLEAR_GRID;
    private int batchesCompleted;
    private CraftInputPlan inputPlan;
    private int fillAttempts;
    private int resultWaitTicks;
    private boolean triedNeiFillThisBatch;
    private boolean neiPending;
    private int fillWait;
    private final Map<Slot, ItemStack> expectedFill = new IdentityHashMap<>();
    private final Map<Slot, ItemStack> beforeBurst = new IdentityHashMap<>();
    private FillStart fillStart;
    private int rejectedFills;
    private final Map<Slot, Slot> toolOrigins = new IdentityHashMap<>();
    private java.util.function.Predicate<Slot> personalTool = slot -> true;

    public void withPersonalTools(java.util.function.Predicate<Slot> personalTool) {
        this.personalTool = personalTool;
    }
    private static final int SETTLE_TICKS = 6;
    private static final int RECEIPT_TIMEOUT_TICKS = 20;
    private int pickupTicks;
    private CraftResultPickup pickup;
    private ClickReceipts.Confirmation shiftConfirmation;
    private ClickReceipts.Confirmation toolTaken, toolPlaced;
    // 同一订单连续使用同一合成格。只保留上一工序已确认归还的工具，换窗或落点变化即失效。
    public static final class ToolReturns {
        private final Map<Slot, CraftResultPickup> receipts = new IdentityHashMap<>();
        public void clear() { receipts.clear(); }
    }

    private ToolReturns returns = new ToolReturns();
    private int echoTicks;
    public void useToolReturns(ToolReturns returns) { this.returns = returns; }

    boolean awaitingReturn(Slot slot) {
        if (needsCleanup(slot)) return false;
        return slot.getHasStack() && ++echoTicks <= SETTLE_TICKS;
    }

    boolean needsCleanup(Slot slot) {
        var returned = returns.receipts.get(slot);
        if (returned != null && returned.returnedToolEcho(null) == slot) return false;
        returns.receipts.remove(slot);
        return slot.getHasStack();
    }
    private Container window;
    private int windowId;
    private final Ae2WindowCache terminal = new Ae2WindowCache();
    private final Ae2GridClear gridClear = new Ae2GridClear();
    private ItemStack[] oldGrid;
    private int aeSyncTicks;
    private boolean terminalUnavailable;
    private final java.util.Set<BlockPos3> triedGrids = new java.util.HashSet<>();
    private String occupiedTerminal = "";

    public boolean mayTryGrid(WorldStation candidate) {
        return candidate != null && candidate.type == com.gtnhrts.world.StationType.CRAFTING_STATION
                && !candidate.pos.equals(station.pos) && !triedGrids.contains(candidate.pos)
                && !candidate.isWirelessCraftingStation()
                && (!candidate.isAeCraftingStation() || occupiedTerminal.isEmpty() && station.isWirelessCraftingStation());
    }

    public CraftStationAction retryAt(ProductionPlan.PlannedStage next) {
        var retry = new CraftStationAction(next).withNextTargetHint(nextTargetHint);
        retry.triedGrids.addAll(triedGrids);
        retry.triedGrids.add(station.pos);
        retry.occupiedTerminal = occupiedTerminal;
        return retry;
    }

    boolean occupiedBackup(List<Slot> grid) {
        return !aeGrid() && !triedGrids.isEmpty() && batchesCompleted == 0 && fillAttempts == 0
                && grid.stream().anyMatch(Slot::getHasStack);
    }

    private Status rejectOccupiedGrid() {
        failureReason = occupiedTerminal.isEmpty() ? RtsI18n.zhEn("备用工作台已有物品", "Backup grid occupied")
                : occupiedTerminal;
        terminalUnavailable = true;
        phase = Phase.CLOSING;
        return Status.RUNNING;
    }

    private boolean returnGridToMe(Minecraft mc, Container open) {
        if (!StorageAccessConfig.get().isStorageWritable(station.pos, null)) return false;
        var prior = UnifiedStorageBridge.readAe2Snapshot(mc, open);
        if (!UnifiedStorageBridge.clearAe2CraftingGrid(open)) return false;
        terminal.sent(station.pos, prior);
        terminal.requireFullSync();
        return true;
    }

    /** A clear can only reduce stacks. Never reclaim new items added by someone else while waiting. */
    private int oldGridItems(List<Slot> grid) {
        if (oldGrid == null) {
            oldGrid = new ItemStack[grid.size()];
            for (int i = 0; i < grid.size(); i++) oldGrid[i] = ItemStack.copyItemStack(grid.get(i).getStack());
        }
        int count = 0;
        for (int i = 0; i < grid.size(); i++) {
            ItemStack current = grid.get(i).getStack();
            if (current == null) {
                oldGrid[i] = null;
                continue;
            }
            if (current.stackSize <= 0 || current.getItem() == null || !ClickPrediction.sameKind(current, oldGrid[i])
                    || current.stackSize > oldGrid[i].stackSize)
                throw new ClickReceipts.Hold("清格期间 AE2 合成格物品已变化，请核对后继续");
            oldGrid[i].stackSize = current.stackSize;
            count += current.stackSize;
        }
        return count;
    }

    private Status reclaimOldGrid(Minecraft mc, ContainerSlotAdapter slots) {
        // Check the whole remainder before picking anything up, then recheck after each receipt.
        Slot first = null;
        for (Slot cell : slots.craftGridSlots) {
            if (!cell.getHasStack()) continue;
            if (first == null) first = cell;
            ItemStack stack = cell.getStack();
            if (HotItemSafetyHelper.unsafeCarrier(mc.thePlayer, stack)
                    || HotItemSafetyHelper.unprotectedHotKey(mc.thePlayer, stack) != null) {
                occupiedTerminal = RtsI18n.zhEn("AE2 合成格有物品未能退回 ME，缺少防护，无法安全收进背包。请手动清格或提供空闲工作台",
                        "ME could not take all grid items. Carrying them requires protection. Clear the grid or provide a free workbench.");
                return rejectOccupiedGrid();
            }
        }
        if (!CraftGridBatch.canReclaim(slots.craftGridSlots, slots.playerSlots)) {
            occupiedTerminal = RtsI18n.zhEn("AE2 合成格有物品未能退回 ME，背包空间不足。请腾出空间或提供空闲工作台",
                    "ME could not take all grid items and your inventory is full. Make room or provide a free workbench.");
            return rejectOccupiedGrid();
        }
        return first == null ? Status.RUNNING : reclaim(mc, slots, first);
    }

    private boolean refreshAfterCraft;
    private boolean pendingTerminalResult;
    private int cleanupGridRetries;
    private boolean needsStorageSpace;
    private boolean finishCurrentBatch;
    private String failureReason = "";

    private CraftInputPlan.Wave plannedWave(int size) {
        if (inputPlan == null) inputPlan = CraftInputPlan.create(stage, size);
        if (inputPlan == null) throw new ClickReceipts.Hold("合成格和计划的材料、工具或数量不符，请重新核对配方");
        return inputPlan.wave(batchesCompleted);
    }

    public boolean needsStorageSpace() { return needsStorageSpace; }

    public void finishCurrentBatch() {
        finishCurrentBatch = true;
        keepOpenOnDone = false;
    }

    public boolean endedEarly() { return finishCurrentBatch && batchesCompleted < stage.batches; }

    /** 只在入包、合成格和点击回执全部核对后，才会增加 batchesCompleted。 */
    public int confirmedOutput() {
        return (int) Math.min(stage.expectedOutputCount, (long) batchesCompleted * stage.recipe.primaryOutputCount);
    }

    private boolean portable() { return station != null && station.isPortableGrid(); }

    private boolean aeGrid() {
        return station != null && station.isAeCraftingStation();
    }

    /** Never restart a stage after placing any materials or claiming a crafting result. */
    public boolean canTryAnotherGrid() {
        return terminalUnavailable && batchesCompleted == 0 && fillAttempts == 0 && !unsettled();
    }

    private boolean unsettled() {
        return gridClear.pending() || unsettledClicks();
    }

    private boolean unsettledClicks() {
        return pickup != null || neiPending || !expectedFill.isEmpty() || !clicker.isIdle()
                || ClickReceipts.live().owns(window);
    }

    private boolean sameCraftWindow(Minecraft mc) {
        return window != null && activeContainer(mc) == window && window.windowId == windowId
                && (station == null || StorageAccessConfig.get().isPublicStationPermitted(station, null))
                && (!aeGrid() || terminal.matches(mc, window, station.pos));
    }

    /** beforeBurst 随客户端预测更新。拒单时另用排队前的格子和背包总量核对，允许同种材料换堆。 */
    private static final class FillStart {
        private final List<Slot> players;
        private final Slot result;
        private final Map<Slot, ItemStack> grid = new IdentityHashMap<>();
        private final Map<ItemStack, Long> materials = new IdentityHashMap<>();

        FillStart(ContainerSlotAdapter slots) {
            players = List.copyOf(slots.playerSlots);
            result = slots.craftResultSlot;
            grid.put(result, ItemStack.copyItemStack(result.getStack()));
            for (var slot : slots.craftGridSlots) grid.put(slot, ItemStack.copyItemStack(slot.getStack()));
        }

        void remember(ItemStack sample) {
            materials.put(sample, count(sample));
        }

        private long count(ItemStack sample) {
            long total = 0;
            for (var slot : players) total += MachineTransfer.count(slot.getStack(), sample);
            return total;
        }

        boolean unchanged(ContainerSlotAdapter slots) {
            return players.equals(slots.playerSlots) && result == slots.craftResultSlot && grid.size() == slots.craftGridSlots.size() + 1
                    && grid.keySet().containsAll(slots.craftGridSlots) && fillMatches(grid)
                    && materials.entrySet().stream().allMatch(e -> count(e.getKey()) == e.getValue());
        }
    }

    @Override public boolean reopenLostOutput(Minecraft mc) { return reopenLostResult(mc); }

    @Override public boolean reconcileRejected(Minecraft mc) {
        if (HeadlessContainerHelper.shouldYieldContainerActions(mc)) return false;
        if ((phase == Phase.CLEANUP_GRID || phase == Phase.CLEAR_GRID) && pickup != null && toolTaken != null && toolPlaced == null
                && sameCraftWindow(mc)) {
            Slot source = pickup.reclaimSource();
            if (source != null && window.getSlot(source.slotNumber) == source
                    && ClickReceipts.live().resyncedPickup(mc.getNetHandler(), window, windowId,
                            source.slotNumber, toolTaken)) {
                var held = mc.thePlayer.inventory.getItemStack();
                // 服务端整窗和光标已同步。空格、空手、背包未变，清格目标已达成。
                if (held == null && !source.getHasStack()) {
                    clicker.clear();
                    returns.receipts.remove(source);
                    pickup = null;
                    toolTaken = null;
                    pickupTicks = 0;
                    return true;
                }
                if (!pickup.resumeReclaim(held)) return false;
                // 已在手上的物品走正常归位流程，保留原来的落点和已完成批数。
                clicker.clear();
                pickupTicks = 0;
                return true;
            }
        }
        return reselectRejectedFill(mc);
    }

    public boolean reselectRejectedFill(Minecraft mc) {
        if (phase != Phase.FILL_GRID || pickup != null || neiPending || fillStart == null
                || rejectedFills >= 3 || mc.thePlayer.inventory.getItemStack() != null || !sameCraftWindow(mc)
                || !ClickReceipts.live().rejectedPickups(mc.getNetHandler(), window, windowId)
                || !fillStart.unchanged(inspectActive(mc, window))) return false;
        rejectedFills++;
        clicker.clear();
        clearFill();
        return true;
    }

    private void clearFill() {
        fillStart = null;
        beforeBurst.clear();
        expectedFill.clear();
        fillWait = 0;
    }

    @Override
    public CursorReturn recoverCursor(Minecraft mc) {
        if (!sameCraftWindow(mc)) return null;
        ItemStack held = mc.thePlayer.inventory.getItemStack();
        if (pickup != null) {
            int result = pickup.heldResult(held);
            if (result == 0) return null;
            clicker.clear();
            return CursorReturn.backpack(mc, window, () -> sameCraftWindow(mc), () -> {
                pickup.returnedResult(result);
                pickupTicks = 0;
                shiftConfirmation = null;
                resumeAfterCursorReturn();
            }).verifyBalance(() -> pickup.returnedBalance(result));
        }
        if (phase == Phase.FILL_GRID && !expectedFill.isEmpty()) {
            // All these moves are before the result click. Even if the server stopped
            // halfway through a burst, the touched slots plus the cursor must balance.
            int missing = 0;
            for (var entry : expectedFill.entrySet()) {
                Slot slot = entry.getKey();
                if (window.getSlot(slot.slotNumber) != slot) return null;
                missing += MachineTransfer.count(entry.getValue(), held) - MachineTransfer.count(slot.getStack(), held);
            }
            if (missing != held.stackSize) return null;
        } else if (session.phase() == ContainerInteractionSession.Phase.OPENING
                || stage.recipe.inputs.stream().noneMatch(spec -> matchesSpec(held, spec))) {
            return null;
        }
        clicker.clear();
        return CursorReturn.backpack(mc, window, () -> sameCraftWindow(mc), () -> {
            // Re-read the actual grid. Never replay the old queue or reset batchesCompleted.
            clearFill();
            neiPending = false;
            if (phase == Phase.TAKE_RESULT) phase = Phase.FILL_GRID;
            resumeAfterCursorReturn();
        });
    }

    // 只有 CursorReturn 已核对同一窗口、空光标和落点后才会进入这里。
    // 已结束会话的回执保持不变，后续会话不能重放原队列或再次点击已取过的结果。
    private void resumeAfterCursorReturn() {
        if (session.result() != null && session.result().failure() == InteractionFailure.RECEIPT_UNCERTAIN) {
            session = createSession();
        }
    }

    /** Keep an occupied grid or an unfinished transfer attached to the same action during a voluntary pause. */
    public CraftStationAction resumeAfterPause() {
        if (unsettled()) return null;
        if (window != null && ContainerSlotAdapter.inspect(window, station, null).craftGridSlots.stream()
                .anyMatch(Slot::getHasStack)) return null;
        return resumeAfterDeposit();
    }

    public CraftStationAction resumeAfterDeposit() {
        if (unsettled()) throw new ClickReceipts.Hold("合成回执未确认，请核对上一次操作");
        CraftStationAction next = new CraftStationAction(stage, false, keepOpenOnDone).withNextTargetHint(nextTargetHint);
        next.personalTool = personalTool;
        next.batchesCompleted = batchesCompleted;
        next.replacementAtBatch = replacementAtBatch;
        return next;
    }

    public IngredientSpec missingToolForResupply() {
        if (needsStorageSpace || cleanupGridRetries != 0) return null;
        return BatchSafetyPolicy.canFetchReplacement(batchesCompleted, replacementAtBatch) ? missingTool : null;
    }

    public CraftStationAction resumeAfterToolFetch() {
        CraftStationAction next = resumeAfterDeposit();
        next.replacementAtBatch = batchesCompleted;
        return next;
    }

    public CraftStationAction(ProductionPlan.PlannedStage stage) {
        this(stage, false, false);
    }

    public CraftStationAction(ProductionPlan.PlannedStage stage, boolean reuseAlreadyOpen, boolean keepOpenOnDone) {
        this.stage = stage;
        this.station = stage.station;
        this.reuseAlreadyOpen = reuseAlreadyOpen && !portable();
        this.keepOpenOnDone = keepOpenOnDone && !portable();
        this.clicker.setFastBurstEnabled(true);
        this.session = createSession();
    }

    private ContainerInteractionSession createSession() {
        if (!portable() || walkAction == null)
            this.walkAction = station != null ? new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint) : null;
        BlockPos3 targetPos = station != null ? station.pos : null;
        return new ContainerInteractionSession(
                targetPos,
                new CraftWindowOpener(),
                new CraftScript(),
                new CraftRuntimeBridge(),
                this.clicker,
                60,
                140).withCoalescedLocalPhases(true);
    }

    public CraftStationAction withNextTargetHint(BlockPos3 hint) {
        this.nextTargetHint = hint;
        if (this.walkAction != null) {
            this.walkAction.setNextTargetHint(hint);
        }
        return this;
    }

    public BlockPos3 getNextTargetHint() {
        return nextTargetHint;
    }

    public void setKeepOpenOnDone(boolean keepOpenOnDone) {
        this.keepOpenOnDone = keepOpenOnDone && !portable();
    }

    public boolean isKeepOpenOnDone() {
        return keepOpenOnDone;
    }

    /** 只允许已完成清理、仍由自动化持有的同一窗口交给后一工序。 */
    public boolean canHandOff(Minecraft mc) {
        return keepOpenOnDone && station != null && phase == Phase.CLOSING && failureReason.isEmpty()
                && batchesCompleted >= stage.batches && window != null && window.windowId == windowId
                && HeadlessContainerHelper.getOpenServerContainer(mc) == window
                && !HeadlessContainerHelper.isPlayerOwnedWindow(mc) && !unsettled();
    }

    public void continueWindow(Minecraft mc, CraftStationAction previous) {
        if (!reuseAlreadyOpen || previous == null || !previous.canHandOff(mc)
                || station == null || !station.pos.equals(previous.station.pos)) {
            throw new ClickReceipts.Hold("连续合成的原窗口已变化，请核对工作台");
        }
        bindWindow(previous.window);
        phase = Phase.CLEAR_GRID;
        this.session = createSession();
    }

    public boolean isReusingAlreadyOpen() {
        return reuseAlreadyOpen;
    }

    public WorldStation getStation() {
        return station;
    }

    private boolean canReopenOnWindowLoss(Minecraft mc) {
        return station != null && !aeGrid() && !portable() && !HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                && activeContainer(mc) == null && !unsettled() && gridReopens < 2
                && (mc.thePlayer.inventory == null || mc.thePlayer.inventory.getItemStack() == null)
                && (phase == Phase.CLEAR_GRID || phase == Phase.FILL_GRID || phase == Phase.TAKE_RESULT);
    }

    /** 成品 Shift 后关窗，保留这一笔的投料和收货基准，重开只对账。 */
    public boolean reopenLostResult(Minecraft mc) {
        if (phase != Phase.TAKE_RESULT || pickup == null || pickup.direct || station == null || aeGrid() || portable()
                || checkingLostResult || gridReopens >= 2 || window == null || resultSlot < 0
                || activeContainer(mc) != null || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                || mc.thePlayer.inventory.getItemStack() != null || clicker.hasQueuedOps()
                || !ClickReceipts.live().lostShift(mc.getNetHandler(), window, windowId, resultSlot)) return false;
        gridReopens++;
        checkingLostResult = true;
        pickupTicks = 0;
        clicker.clear();
        window = null;
        session = createSession();
        return true;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (station != null && !StorageAccessConfig.get().isPublicStationPermitted(station, null)) {
            failureReason = "工作站受保护，已停止交互 @" + station.pos;
            if (unsettled() || batchesCompleted > 0) throw new ClickReceipts.Hold(failureReason);
            return Status.FAILED;
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        if (session.tick(mc) != IInteractionSession.State.FINISHED) {
            return Status.RUNNING;
        }
        if (portable() && !walkAction.restorePortable(mc)) return Status.RUNNING;
        InteractionResult res = session.result();
        if (res != null && res.isOk()) {
            return Status.DONE;
        }
        InteractionFailure code = res != null && res.failure() != null ? res.failure() : InteractionFailure.INTERNAL_ERROR;
        String detail = res != null && !res.detail().isEmpty() ? res.detail() : failureReason;
        if (code == InteractionFailure.WINDOW_CHANGED && session.window() != null && canReopenOnWindowLoss(mc)) {
            gridReopens++;
            window = null;
            phase = Phase.CLEAR_GRID;
            session = createSession();
            return Status.RUNNING;
        }
        if (code == InteractionFailure.RECEIPT_UNCERTAIN || (code == InteractionFailure.WINDOW_CHANGED && window != null)) {
            throw new ClickReceipts.Hold(detail.isEmpty() ? "合成窗口已变化，请核对背包、合成格和光标物品" : detail);
        }
        if (!detail.isEmpty()) failureReason = detail;
        return Status.FAILED;
    }

    /** 兼容背包 2x2（windowId == 0）与实体工作台/AE2 终端（windowId > 0）的运行时端口。 */
    private final class CraftRuntimeBridge implements ContainerInteractionSession.RuntimeBridge {
        @Override
        public boolean isWindowStillValid(Minecraft mc, Container expected) {
            if (mc == null || mc.thePlayer == null || expected == null) return false;
            if (HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return false;
            return activeContainer(mc) == expected && (station == null || expected.windowId > 0);
        }

        @Override
        public boolean isWaitingWindowSync(Container window) {
            return portable() && !com.gtnhrts.interaction.window.ChestWindowSync.received(window);
        }

        @Override
        public boolean hasUnsettledReceipts() {
            return ClickReceipts.live().unsettled();
        }

        @Override
        public boolean hasCursorItem(Minecraft mc) {
            return mc != null && mc.thePlayer != null
                    && mc.thePlayer.inventory != null
                    && mc.thePlayer.inventory.getItemStack() != null;
        }

        @Override
        public boolean tickClicks(Minecraft mc, GuiClickDriver clicks) {
            return clicks.tick(mc);
        }

        @Override
        public void closeWindowSafely(Minecraft mc) {
            if (station != null) {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
            }
        }
    }

    /** 统一处理：工作台续窗复用、寻路开窗、以及背包 2x2 合成前的旧容器清理与回退同步。 */
    private final class CraftWindowOpener implements IBlockOpener {
        private final WalkAndOpenOpener walkOpener = walkAction != null ? WalkAndOpenOpener.of(walkAction) : null;
        private Container opened;
        private boolean immediate;
        private InteractionFailure failCode;
        private String failDetail = "";

        @Override
        public Status tick(Minecraft mc) {
            if (station == null) {
                // 执行玩家自身背包 2x2 合成（windowId == 0）前，先清空光标并安全关闭残留的外部服务端容器，防止点击包被服务端拒收
                if (BatchSafetyPolicy.requiresClosingOpenServerContainerForInv2x2(
                        true, HeadlessContainerHelper.isServerContainerOpen(mc))) {
                    Container lingering = mc.thePlayer.openContainer;
                    if (!clicker.isIdle() || (lingering != null && !clicker.ensureCursorEmpty(mc, lingering))) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.RUNNING;
                }
                if (ClickReceipts.live().unsettled() || InventoryReturnSync.waiting(mc.thePlayer)) return Status.RUNNING;
                opened = mc.thePlayer.inventoryContainer;
                immediate = true;
                return Status.OPENED;
            }

            if (window != null) {
                opened = window;
                immediate = true;
                return Status.OPENED;
            }
            if (reuseAlreadyOpen && !checkingLostResult) {
                Container already = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (already != null && aeGrid() == UnifiedStorageBridge.isAe2MonitorableContainer(already)) {
                    ContainerSlotAdapter existingSlots = ContainerSlotAdapter.inspect(already, station, null);
                    if (existingSlots.craftGridSlots.size() >= 9 && existingSlots.craftResultSlot != null) {
                        opened = already;
                        immediate = true;
                        return Status.OPENED;
                    }
                }
            }
            Status st = walkOpener.tick(mc);
            if (st == Status.RUNNING) return Status.RUNNING;
            if (st == Status.FAILED) {
                terminalUnavailable = aeGrid() || !triedGrids.isEmpty();
                failCode = walkOpener.failure();
                failDetail = walkOpener.failureDetail();
                return Status.FAILED;
            }
            Container open = activeContainer(mc);
            if (aeGrid() && !UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                terminalUnavailable = true;
                failCode = InteractionFailure.OPEN_TIMEOUT;
                failDetail = RtsI18n.zhEn("未打开 AE2 合成终端", "Could not open the AE2 crafting terminal.");
                return Status.FAILED;
            }
            opened = open;
            immediate = false;
            return Status.OPENED;
        }

        @Override public Container openedContainer(Minecraft mc) { return opened; }
        @Override public InteractionFailure failure() { return failCode; }
        @Override public String failureDetail() { return failDetail; }
        @Override public boolean openedImmediately() { return immediate; }
        @Override public String statusText() { return walkOpener != null ? walkOpener.statusText() : ""; }
        @Override public void cancel(Minecraft mc) { if (walkOpener != null) walkOpener.cancel(mc); }
    }

    /** 合成业务脚本：把窗口生命周期托管给 {@link ContainerInteractionSession}，自身专注摆格、取成品与回执核对。 */
    private final class CraftScript implements ContainerInteractionScript {
        private int initialBatches = -1;

        @Override
        public void onWindowReady(Minecraft mc, Container open, GuiClickDriver clicks) {
            if (window == null) bindWindow(open);
            // 归位后继续核对原有 pickup / 填格阶段，不能将待核实的成品当成清格余料。
            initialBatches = batchesCompleted;
        }

        private int craftedInSession() {
            if (initialBatches < 0) return 0;
            return (int) Math.min(Integer.MAX_VALUE, (long) (batchesCompleted - initialBatches) * stage.recipe.primaryOutputCount);
        }

        @Override
        public boolean isTargetStillValid(Minecraft mc, Container open) {
            if (window == null || open != window || window.windowId != windowId) return false;
            if (portable() && !walkAction.portableStillHeld(mc))
                throw new ClickReceipts.Hold("随身工作台已换位，请核对合成格和手持物");
            if (aeGrid() && (phase != Phase.CLEAR_GRID || gridClear.pending() || pickup != null) && !terminalUnavailable
                    && !terminal.matches(mc, open, station.pos)) {
                throw new ClickReceipts.Hold("AE2 合成终端或无线连接已变化，请核对合成格");
            }
            return true;
        }

        @Override
        public boolean hasPendingTransfer() {
            return unsettled();
        }

        @Override
        public ClickDispatch handlePendingClicks(Minecraft mc, Container open, GuiClickDriver clicks) {
            if (checkingLostResult) {
                if (mc.thePlayer.inventory.getItemStack() == null
                        && com.gtnhrts.interaction.window.ChestWindowSync.received(open)
                        && pickup.rebindShift(inspectActive(mc, open).craftGridSlots, toolOrigins)) {
                    if (pickup.received(null, false) > 0) {
                        pickupTicks = SETTLE_TICKS;
                        observePickup(null);
                        checkingLostResult = false;
                        com.gtnhrts.FailureLog.event("重开工作台确认成品已入包，累计批次=" + batchesCompleted);
                        return ClickDispatch.CONSUMED;
                    }
                    if (pickup.shiftRolledBack()) {
                        checkingLostResult = false;
                        pickup = null;
                        shiftConfirmation = null;
                        pickupTicks = 0;
                        phase = Phase.TAKE_RESULT;
                        com.gtnhrts.FailureLog.event("重开工作台确认成品未入包且材料都在，重新核对结果槽");
                        return ClickDispatch.CONSUMED;
                    }
                }
                if (++pickupTicks < RECEIPT_TIMEOUT_TICKS) return ClickDispatch.CONSUMED;
                throw new ClickReceipts.Hold(stage.recipe.primaryOutput.displayName + " 重开后背包增量与合成格用料仍无法核对");
            }
            if (pickup != null) {
                Status status = confirmPickup(mc);
                if (pickup != null || status != Status.RUNNING) {
                    return status == Status.FAILED ? ClickDispatch.FAILED : ClickDispatch.CONSUMED;
                }
            }
            if (!clicks.isIdle()) {
                if (phase == Phase.FILL_GRID) {
                    if (!fillMatches(beforeBurst)) {
                        throw new ClickReceipts.Hold("填格连点前原料或目标格变化，请核对材料");
                    }
                    if (clicks.tick(mc)) {
                        beforeBurst.replaceAll((slot, old) -> ItemStack.copyItemStack(slot.getStack()));
                    }
                } else {
                    clicks.tick(mc);
                }
                return ClickDispatch.CONSUMED;
            }
            return ClickDispatch.UNHANDLED;
        }

        @Override
        public StepState tickOpen(Minecraft mc, Container open, GuiClickDriver clicks) {
            // Clearing an empty grid, recognising a complete recipe and closing an empty
            // window are local checks. Do not spend a network tick on each phase change.
            for (int i = 0; i < 4; i++) {
                Phase before = phase;
                if (phase == Phase.CLOSING) {
                    return StepState.COMPLETE;
                }
                Status status = advance(mc);
                if (status == Status.FAILED) {
                    return StepState.FAILED;
                }
                if (phase == Phase.CLOSING) {
                    return StepState.COMPLETE;
                }
                if (phase == before || pickup != null || !clicker.isIdle()
                        || !failureReason.isEmpty() || aeGrid()
                        || ClickReceipts.live().unsettled()) {
                    return StepState.CONTINUE;
                }
            }
            return phase == Phase.CLOSING ? StepState.COMPLETE : StepState.CONTINUE;
        }

        @Override
        public StepState prepareClose(Minecraft mc, Container open, GuiClickDriver clicks) {
            if (open == null || unsettled() || mc.thePlayer.inventory.getItemStack() != null) {
                throw new ClickReceipts.Hold("结束合成前检测到未完成操作，请核对窗口和持物");
            }
            if (!terminalUnavailable) {
                List<Slot> grid = inspectActive(mc, open).craftGridSlots;
                if (grid.size() != (station == null ? 4 : 9) || grid.stream().anyMatch(CraftStationAction.this::needsCleanup)) {
                    throw new ClickReceipts.Hold("结束合成前检测到余料或槽位变化，请核对合成格");
                }
            }
            if (aeGrid() && !refreshAfterCraft && !terminalUnavailable && batchesCompleted > 0
                    && StationRegistry.get().hasCachedStorage(station.pos)
                    && !StationRegistry.get().matchesObservedAe2(station.pos, open,
                            UnifiedStorageBridge.readAe2Snapshot(mc, open))) {
                refreshAfterCraft = true;
            }
            if (refreshAfterCraft && !terminal.observe(mc, open, station.pos)) return StepState.CONTINUE;
            return failureReason.isEmpty() ? StepState.COMPLETE : StepState.FAILED;
        }

        @Override
        public boolean keepWindowOpenOnSuccess() {
            return keepOpenOnDone && failureReason.isEmpty();
        }

        @Override
        public boolean keepWindowOpenOnCancel(Minecraft mc) {
            return station != null && window != null
                    && HeadlessContainerHelper.getOpenServerContainer(mc) == window
                    && window.windowId == windowId
                    && (unsettled() || inspectActive(mc, window).craftGridSlots.stream().anyMatch(Slot::getHasStack));
        }

        @Override
        public void onCancel(Minecraft mc) {
            if (keepWindowOpenOnCancel(mc)) {
                HeadlessContainerHelper.requestPlayerHandoff(mc);
            }
        }

        @Override
        public InteractionResult buildSuccessResult(BlockPos3 targetPos) {
            return InteractionResult.success(targetPos).crafted(craftedInSession()).build();
        }

        @Override
        public InteractionResult buildFailureResult(BlockPos3 targetPos, InteractionFailure failure, String detail) {
            return InteractionResult.fail(failure, targetPos, detail).crafted(craftedInSession()).build();
        }

        @Override
        public InteractionFailure scriptFailure() {
            if (needsStorageSpace) return InteractionFailure.INVENTORY_FULL;
            if (terminalUnavailable) return InteractionFailure.OPEN_TIMEOUT;
            return InteractionFailure.STOCK_SHORT;
        }

        @Override
        public String scriptFailureDetail() {
            return failureReason;
        }

        @Override
        public String statusText() {
            String where = station != null ? station.displayName
                    : RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2");
            return RtsI18n.trf("gtnhrts.action.crafting",
                    "Crafting on %s (%d/%dx %s)", where, batchesCompleted, stage.batches, stage.recipe.primaryOutput.displayName);
        }
    }

    private Status advance(Minecraft mc) {
        switch (phase) {
            case CLEAR_GRID: {
                Container open = activeContainer(mc);
                if (open == null) {
                    failureReason = "Crafting station GUI closed unexpectedly";
                    return Status.FAILED;
                }
                if (window == null) bindWindow(open);
                if (aeGrid() && mc.thePlayer.inventory.getItemStack() != null)
                    throw new ClickReceipts.Hold("清空 AE2 合成格前光标已变化，请核对持物");
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (aeGrid() && aeSyncTicks++ < 5
                        && !com.gtnhrts.interaction.window.ChestWindowSync.received(open)
                        && !UnifiedStorageBridge.readAe2Snapshot(mc, open).available()) return Status.RUNNING;
                ContainerSlotAdapter slots = inspectActive(mc, open);
                if (aeGrid()) {
                    if (!terminal.matches(mc, open, station.pos)
                            || slots.craftGridSlots.size() != 9 || slots.craftResultSlot == null) {
                        terminalUnavailable = true;
                        failureReason = RtsI18n.zhEn("需要带九宫格的 AE2 合成终端", "An AE2 terminal with a crafting grid is required.");
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    if (ClickReceipts.live().unsettled() || unsettledClicks()) return Status.RUNNING;
                    var step = gridClear.advance(batchesCompleted, fillAttempts, oldGridItems(slots.craftGridSlots),
                            () -> returnGridToMe(mc, open));
                    if (gridClear.movedToMe()) refreshAfterCraft = true;
                    if (step == Ae2GridClear.Step.WAIT) return Status.RUNNING;
                    if (step == Ae2GridClear.Step.HOLD)
                        throw new ClickReceipts.Hold("合成期间 AE2 合成格已有物品，请核对后继续");
                    if (step == Ae2GridClear.Step.RECLAIM) return reclaimOldGrid(mc, slots);
                    oldGrid = null;
                    cleanupGridRetries = 0;
                } else {
                    if (occupiedBackup(slots.craftGridSlots)) return rejectOccupiedGrid();
                    if (slots.craftGridSlots.size() != (station == null ? 4 : 9) || slots.craftResultSlot == null)
                        throw new ClickReceipts.Hold("无法确认合成格和结果槽，请检查合成窗口");
                    for (Slot g : slots.craftGridSlots) {
                        if (awaitingReturn(g)) return Status.RUNNING;
                        if (g.getHasStack()) return reclaim(mc, slots, g);
                    }
                }
                if (finishCurrentBatch || batchesCompleted >= stage.batches) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                returns.clear();
                fillAttempts = 0;
                triedNeiFillThisBatch = false;
                fillWait = 0;
                phase = Phase.FILL_GRID;
                return Status.RUNNING;
            }

            case FILL_GRID: {
                Container open = activeContainer(mc);
                if (open == null) {
                    failureReason = "Crafting station GUI closed during grid fill";
                    return Status.FAILED;
                }
                if (!clicker.isIdle()) {
                    if (!fillMatches(beforeBurst))
                        throw new ClickReceipts.Hold("填格连点前原料或目标格变化，请核对材料");
                    if (clicker.tick(mc)) beforeBurst.replaceAll((slot, old) -> ItemStack.copyItemStack(slot.getStack()));
                    return Status.RUNNING;
                }
                if (!expectedFill.isEmpty()) {
                    if (mc.thePlayer.inventory.getItemStack() != null || !fillMatches(expectedFill)) return waitForFill();
                    clearFill();
                }
                if (mc.thePlayer.inventory.getItemStack() != null)
                    throw new ClickReceipts.Hold("填格时光标物品变化，请核对背包和合成格");
                ContainerSlotAdapter slots = inspectActive(mc, open);
                int gridSize = slots.craftGridSlots.size(); // 2x2 合成格为 4 格，3x3 工作台为 9 格
                if (finishCurrentBatch && !neiPending) {
                    phase = Phase.CLEANUP_GRID;
                    return Status.RUNNING;
                }
                if (gridSize != (station == null ? 4 : 9) || slots.craftResultSlot == null)
                    throw new ClickReceipts.Hold("填格时合成窗口已变化，请核对背包和合成格");
                // 将配方输入（2x2 或 3x3 有序/无序）严格按当前打开容器的实际网格尺寸（4 格或 9 格）对齐映射，消除 2x2 配方在 3x3 工作站内的行跨度错位
                var wave = plannedWave(gridSize);
                IngredientSpec[] targetPattern = wave.pattern();

                // 在调用 NEI 自动填格或手动摆放原料之前，同时计算 GT 工具安全耐久上限与玩家背包输出容纳上限，
                // 确保 Shift 点击输出槽 craftResultSlot 时绝不会敲爆残血 GT 工具，也绝不会导致不可堆叠/小堆叠产物
                // （maxStackSize == 1 或 16）因放不下而溢出卡死！
                int remainingBatches = wave.batches();
                if (remainingBatches <= 0) {
                    phase = Phase.CLEANUP_GRID;
                    return Status.RUNNING;
                }
                CraftGridBatch grid = CraftGridBatch.inspect(slots.craftGridSlots, targetPattern, stage.recipe.shaped);
                if (neiPending) {
                    if (grid == null) return waitForFill();
                    neiPending = false;
                    fillWait = 0;
                }
                if (grid != null && grid.toolUses() > 0) {
                    resultWaitTicks = 0;
                    phase = Phase.TAKE_RESULT;
                    return Status.RUNNING;
                }
                int maxSafeToolBatches = computeMaxSafeToolBatches(slots, targetPattern, remainingBatches);
                int maxOutputBatchesFit = computeMaxOutputBatchesFit(
                        slots, stage.recipe.primaryOutput, stage.recipe.primaryOutputCount);
                boolean freesSlotOnFill = maxOutputBatchesFit <= 0
                        && (singleBatchFreesAnyPlayerSlot(slots, stage.recipe.inputs)
                        || slots.playerSlots.stream().anyMatch(slot -> emptiesIngredientSlot(stage, slot.getStack())));
                int safeBatchCap = BatchSafetyPolicy.computeSafeBatchCap(
                        remainingBatches, maxSafeToolBatches, maxOutputBatchesFit, freesSlotOnFill);

                if (safeBatchCap <= 0) {
                    needsStorageSpace = true;
                    failureReason = "Player inventory full while crafting " + stage.recipe.primaryOutput.displayName;
                    phase = Phase.CLEANUP_GRID;
                    return Status.RUNNING;
                }

                // Empty plain matrix: honour the planner's exact material variants, including
                // ore dictionary choices. No NEI GUI manager is required for background windows.
                if (grid == null) {
                    var fill = CraftGridFill.plan(slots, targetPattern, safeBatchCap);
                    if (fill != null) {
                        if (station != null && !portable() && !aeGrid() && slots.storageSlots.isEmpty()
                                && !triedNeiFillThisBatch && HeadlessContainerHelper.getActiveHeadlessGui() != null
                                && cpw.mods.fml.common.Loader.isModLoaded("NotEnoughItems")) {
                            triedNeiFillThisBatch = true;
                            boolean sent = NeiBookmarkCraft.tryCraft(mc, open, stage.recipe, slots.craftGridSlots,
                                    fill.moves(), fill.batches(), () -> {
                                        var actual = CraftGridBatch.inspect(slots.craftGridSlots, targetPattern, stage.recipe.shaped);
                                        var result = slots.craftResultSlot.getStack();
                                        if (actual == null || actual.craftable() != fill.batches()
                                                || actual.pickupLimit(slots.craftGridSlots, slots.playerSlots, result,
                                                        remainingBatches, false) != fill.batches()
                                                || result.stackSize > result.getMaxStackSize()
                                                || !matchesCraftOutput(result, stage.recipe.primaryOutput)) return false;
                                        return beginPickup(slots, actual, result) != null;
                                    });
                            if (sent) {
                                fillAttempts += fill.moves().size();
                                neiPending = pickup == null;
                                if (pickup != null) {
                                    pickup.recordShift();
                                    shiftConfirmation = ClickReceipts.live().confirmation(open);
                                }
                                GtnhRtsMod.LOG.info("[CraftStation] NEI bookmark ×{} (shift={})", fill.batches(), !neiPending);
                                return Status.RUNNING;
                            }
                        }
                        fillAttempts += fill.moves().size();
                        for (var move : fill.moves().entrySet()) {
                            expectFill(slots, move.getKey(), move.getValue(), fill.batches());
                            clicker.enqueueMultiSlotDistribute(open, move.getKey(), move.getValue(), fill.batches());
                        }
                        return Status.RUNNING;
                    }
                }

                // 特殊网格保留 GTNH NEI 原生的 CraftingStationOverlayHandler / DefaultOverlayHandler 填格。
                // Bug #11：即便后续批次中非消耗的 GT 工具仍留在合成格内，也允许继续调用 NEI 自动补齐原料，
                // 并将单轮批量严格限制在 safeBatchCap（受工具剩余耐久与背包可用输出空间双重约束！）以内。
                List<Integer> fillOrder = new ArrayList<>(gridSize);
                boolean hasMaterialChoice = wave.choices();
                boolean needsToolCheck = grid != null && grid.toolUses() <= 0;
                for (int index = 0; index < gridSize; index++) {
                    fillOrder.add(index);
                    hasMaterialChoice |= targetPattern[index] != null && targetPattern[index].hasMaterialChoice();
                    // 工具用尽后让逐格检查处理退回和补给，避免把缺少工具的半次填格误当成 NEI 回执。
                    // NEI 不返回工具来源。工具首次入格时自己选择实物，后续补料仍能走快捷填充。
                    if (targetPattern[index] != null && targetPattern[index].nonConsumed
                            && !slots.craftGridSlots.get(index).getHasStack())
                        needsToolCheck = true;
                }
                if (hasMaterialChoice) {
                    fillOrder.sort(java.util.Comparator.comparingInt(index ->
                            targetPattern[index] == null ? -1 : targetPattern[index].allocationPriority()));
                }
                if (!triedNeiFillThisBatch && station != null && !portable() && !aeGrid() && !hasMaterialChoice && !needsToolCheck) {
                    triedNeiFillThisBatch = true;
                    boolean hasNearBreakingToolInGrid = false;
                    for (Slot gs : slots.craftGridSlots) {
                        if (gs.getHasStack() && ToolSet1710.isNearBreaking(gs.getStack())) {
                            hasNearBreakingToolInGrid = true;
                            break;
                        }
                    }
                    if (!hasNearBreakingToolInGrid) {
                        neiPending = true;
                        int transferred = NeiCraftingOverlayHelper.tryFillViaNei(mc, stage.recipe, safeBatchCap);
                        if (transferred > 0) return Status.RUNNING;
                        neiPending = false;
                    }
                }

                int directBatch = safeBatchCap;
                int movedThisTick = 0;
                java.util.Set<Integer> scheduledGridSlots = new java.util.HashSet<>();
                java.util.Set<Integer> usedPlayerSlots = new java.util.HashSet<>();
                // 按对齐到当前网格宽度后的 targetPattern 逐格校验、清理残留错位物品或填放所需原料
                for (int targetGridIndex : fillOrder) {
                    if (scheduledGridSlots.contains(targetGridIndex)) {
                        continue;
                    }
                    IngredientSpec spec = targetPattern[targetGridIndex];
                    Slot gridSlot = slots.craftGridSlots.get(targetGridIndex);
                    if (spec == null) {
                        if (gridSlot.getHasStack()) {
                            return reclaim(mc, slots, gridSlot);
                        }
                        continue;
                    }
                    // 当前格子已放有匹配原料（或上一批留下的非消耗 GT 合成工具）：
                    if (gridSlot.getHasStack() && matchesSpec(gridSlot.getStack(), spec)) {
                        if (!spec.nonConsumed || !ToolSet1710.isUnusableForCrafting(gridSlot.getStack())) {
                            continue;
                        }
                    }
                    if (gridSlot.getHasStack()) {
                        GtnhRtsMod.LOG.info("[CraftStation] Clearing mismatched item {} from grid[{}] (expected {})",
                                gridSlot.getStack().getDisplayName(), targetGridIndex, spec.label);
                        return reclaim(mc, slots, gridSlot);
                    }
                    if (fillAttempts >= 40) {
                        if (!expectedFill.isEmpty()) return Status.RUNNING;
                        failureReason = "Too many attempts filling crafting grid for " + stage.recipe.primaryOutput.displayName;
                        phase = Phase.CLEANUP_GRID;
                        return Status.RUNNING;
                    }
                    Slot playerSrc = findPlayerSlotForSpec(slots, spec);
                    if (playerSrc == null) {
                        if (movedThisTick > 0) {
                            return Status.RUNNING; // 等待已排队的点击序列先同步更新各槽位的物品数量
                        }
                        // 合成结果和退回的工具可能分两次同步。只等非消耗工具，不重复点击结果格。
                        if (spec.nonConsumed && missingToolTicks++ < 10) return Status.RUNNING;
                        missingTool = spec.nonConsumed ? spec : null;
                        GtnhRtsMod.LOG.warn("[CraftStation] Missing {} for grid[{}] (recipe={}, gridFilledSoFar={})",
                                spec.label, targetGridIndex, stage.recipe.recipeId, dumpGrid(slots));
                        failureReason = "Missing crafting ingredient in inventory: " + spec.label;
                        phase = Phase.CLEANUP_GRID;
                        return Status.RUNNING;
                    }
                    ItemStack srcStack = playerSrc.getStack();
                    if (usedPlayerSlots.contains(playerSrc.slotNumber)) {
                        return Status.RUNNING; // 等待已排队的点击操作先同步完该槽位更新后的堆叠数量
                    }
                    boolean isNbtOrTool = spec.nonConsumed || srcStack.isItemStackDamageable()
                            || srcStack.getMaxStackSize() <= 1
                            || srcStack.getItem().hasContainerItem(srcStack);
                    if (!isNbtOrTool) {
                        // 收集所有需要放入同一种原料栈的空闲合成槽，实现一次拿起、多格分摊摆放！
                        java.util.List<Slot> matchingGridSlots = new java.util.ArrayList<>();
                        for (int gi2 = targetGridIndex; gi2 < gridSize; gi2++) {
                            IngredientSpec sp2 = targetPattern[gi2];
                            if (sp2 == null || sp2.nonConsumed || scheduledGridSlots.contains(gi2)
                                    || sp2.allocationPriority() != spec.allocationPriority()) continue;
                            Slot gs2 = slots.craftGridSlots.get(gi2);
                            if (!gs2.getHasStack() && matchesSpec(srcStack, sp2)) {
                                matchingGridSlots.add(gs2);
                            }
                        }
                        if (!matchingGridSlots.isEmpty()) {
                            int usable = slots.playerSlots.contains(playerSrc) ? ProductionInventory.usable(srcStack) : srcStack.stackSize;
                            int amtPerSlot = Math.min(directBatch, Math.min(srcStack.getMaxStackSize(),
                                    Math.max(1, usable / matchingGridSlots.size())));
                            int fillable = Math.min(matchingGridSlots.size(), usable / amtPerSlot);
                            java.util.List<Slot> subset = matchingGridSlots.subList(0, fillable);
                            for (Slot gs2 : subset) {
                                int gi2 = slots.craftGridSlots.indexOf(gs2);
                                scheduledGridSlots.add(gi2);
                            }
                            fillAttempts += subset.size();
                            usedPlayerSlots.add(playerSrc.slotNumber);
                            expectFill(slots, playerSrc, subset, amtPerSlot);
                            movedThisTick += clicker.enqueueMultiSlotDistribute(open, playerSrc, subset, amtPerSlot);
                            continue;
                        }
                    }
                    int wantInSlot = 1;
                    fillAttempts++;
                    // 按映射后的目标合成槽位索引 targetGridIndex 执行单件精确移入并登记已调度槽位
                    GtnhRtsMod.LOG.info("[CraftStation] Placing {}x into grid[{}] (slot {}) from player slot {} ({}x {})",
                            wantInSlot, targetGridIndex, gridSlot.slotNumber, playerSrc.slotNumber,
                            srcStack.stackSize, srcStack.getDisplayName());
                    // 工具和特殊物品的来源、归还规则不同，不参与普通填格重选。
                    expectFill(null, playerSrc, List.of(gridSlot), wantInSlot);
                    if (spec.nonConsumed) toolOrigins.put(gridSlot, playerSrc);
                    clicker.enqueueMoveExact(open, playerSrc, gridSlot, wantInSlot);
                    scheduledGridSlots.add(targetGridIndex);
                    usedPlayerSlots.add(playerSrc.slotNumber);
                    movedThisTick++;
                    if (fillAttempts >= 16) {
                        clicker.setCooldown(2);
                    }
                    if (movedThisTick >= 9) {
                        return Status.RUNNING;
                    }
                }
                if (movedThisTick > 0) {
                    return Status.RUNNING;
                }

                throw new ClickReceipts.Hold("合成格未能与配方逐格匹配，请核对材料和工具");
            }

            case TAKE_RESULT: {
                Container open = activeContainer(mc);
                ContainerSlotAdapter slots = inspectActive(mc, open);
                if (slots.craftResultSlot == null || slots.craftGridSlots.size() != (station == null ? 4 : 9)
                        || mc.thePlayer.inventory.getItemStack() != null || !clicker.isIdle())
                    throw new ClickReceipts.Hold("取成品前合成窗口或光标已变化");
                IngredientSpec[] pattern = plannedWave(slots.craftGridSlots.size()).pattern();
                CraftGridBatch grid = CraftGridBatch.inspect(slots.craftGridSlots, pattern, stage.recipe.shaped);
                if (grid == null) throw new ClickReceipts.Hold("取成品前合成格已变化，请核对配方");
                if (grid.toolUses() <= 0) {
                    phase = Phase.FILL_GRID;
                    return Status.RUNNING;
                }
                ItemStack out = slots.craftResultSlot.getStack();
                if (out == null || out.stackSize != stage.recipe.primaryOutputCount
                        || !matchesCraftOutput(out, stage.recipe.primaryOutput)) {
                    resultWaitTicks++;
                    if (resultWaitTicks > 25) {
                        StringBuilder gridDump = new StringBuilder();
                        for (int gi = 0; gi < slots.craftGridSlots.size(); gi++) {
                            ItemStack gs = slots.craftGridSlots.get(gi).getStack();
                            if (gi > 0) gridDump.append(", ");
                            gridDump.append(gi).append("=").append(gs != null ? (ItemKeyAdapter.fromStack(gs) + "x" + gs.stackSize) : "empty");
                        }
                        GtnhRtsMod.LOG.error("[CraftStation] Result mismatch for {} (recipeId={}, expected={}, actualOut={}, grid=[{}], pattern={})",
                                stage.recipe.primaryOutput.displayName, stage.recipe.recipeId,
                                stage.recipe.primaryOutput,
                                out != null ? (ItemKeyAdapter.fromStack(out) + "x" + out.stackSize) : "null",
                                gridDump, stage.recipe.craftingGrid);
                        failureReason = "Crafting recipe output did not appear for "
                                + stage.recipe.primaryOutput.displayName;
                        phase = Phase.CLEANUP_GRID;
                    }
                    return Status.RUNNING;
                }

                if (beginPickup(slots, grid, out) == null) return Status.RUNNING;
                if (aeGrid()) {
                    // AE2 may refill the crafting grid from the network. Never plan against its old counts.
                    terminal.beforeCraft(mc, open, station.pos, gridClear.movedToMe());
                    pendingTerminalResult = true;
                    if (!UnifiedStorageBridge.craftBatch(open, slots.craftResultSlot, pickup.limit, !pickup.direct))
                        throw new ClickReceipts.Hold("AE2 合成请求未确认，请核对合成格和光标");
                    GtnhRtsMod.LOG.info("[CraftStation] AE2 {} ×{}", pickup.direct ? "CRAFT_ITEM" : "CRAFT_SHIFT", pickup.limit);
                } else {
                    if (pickup.direct) clicker.enqueueLeftClick(open, slots.craftResultSlot.slotNumber);
                    else clicker.enqueueShiftClick(open, slots.craftResultSlot.slotNumber);
                    dispatchNow(mc);
                    if (!pickup.direct) {
                        pickup.recordShift();
                        shiftConfirmation = ClickReceipts.live().confirmation(open);
                    }
                }
                return Status.RUNNING;
            }

            case CLEANUP_GRID: {
                Container open = activeContainer(mc);
                if (!clicker.isIdle()) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (mc.thePlayer.inventory.getItemStack() != null)
                    throw new ClickReceipts.Hold("清空合成格前光标已变化，请核对持物");
                ContainerSlotAdapter slots = inspectActive(mc, open);
                if (slots.craftGridSlots.size() != (station == null ? 4 : 9))
                    throw new ClickReceipts.Hold("清理时无法确认合成格，请核对材料和工具");
                for (Slot g : slots.craftGridSlots) {
                    if (needsCleanup(g))
                        return reclaim(mc, slots, g);
                }
                cleanupGridRetries = 0;
                phase = Phase.CLOSING;
                return Status.RUNNING;
            }

            case CLOSING:
                return Status.RUNNING;
        }
        return Status.RUNNING;
    }

    /** Bind the live grid, output and destination baseline immediately before sending a single click. */
    CraftResultPickup beginPickup(ContainerSlotAdapter slots, CraftGridBatch grid, ItemStack out) {
        if (pickup != null || grid == null || grid.toolUses() <= 0 || out == null
                || out.stackSize != stage.recipe.primaryOutputCount || !matchesCraftOutput(out, stage.recipe.primaryOutput)
                || !stage.recipe.matchesToolMaterial(out))
            throw new ClickReceipts.Hold("合成结果或工具发生变化，请核对合成格");
        int remaining = plannedWave(slots.craftGridSlots.size()).batches();
        boolean single = portable() || out.stackSize > out.getMaxStackSize()
                || CraftResultPickup.mayRefillStorage(slots.storageSlots, out);
        // Vanilla retries Shift while the same product is visible, even if the recipe changes.
        // A shorter ingredient stack alone cannot enforce the order or tool limit.
        int cap = Math.min(remaining, grid.toolUses());
        for (int i = 0; i < grid.pattern().length; i++) {
            IngredientSpec spec = grid.pattern()[i];
            ItemStack gridStack = slots.craftGridSlots.get(i).getStack();
            if (spec != null && spec.nonConsumed && BatchSafetyPolicy.requiresSinglePickupForTool(
                    ToolSet1710.hasGtWear(gridStack),
                    ToolSet1710.isElectricGtTool(gridStack),
                    gridStack.getItem().doesContainerItemLeaveCraftingGrid(gridStack)))
                single = true;
            if (spec != null && !spec.nonConsumed && (aeGrid() ? gridStack.getItem().hasContainerItem(gridStack)
                    : gridStack.stackSize > cap))
                single = true;
        }
        int limit = aeGrid() ? grid.terminalBatches(slots.craftGridSlots, slots.playerSlots, out, remaining, single)
                : grid.pickupLimit(slots.craftGridSlots, slots.playerSlots, out, remaining, single);
        if (limit == 0) {
            needsStorageSpace = remaining > 0;
            if (needsStorageSpace)
                failureReason = "Player inventory full while collecting crafted " + stage.recipe.primaryOutput.displayName;
            phase = Phase.CLEANUP_GRID;
            return null;
        }
        // Shift has no quantity argument. Never rely on clamping an estimate after dispatch.
        boolean direct = single || (aeGrid() ? limit == 1 || limit < out.getMaxStackSize() / out.stackSize
                : limit < grid.craftable());
        pickup = new CraftResultPickup(slots.playerSlots, out, slots.craftGridSlots, grid, limit, direct, aeGrid());
        resultSlot = slots.craftResultSlot == null ? -1 : slots.craftResultSlot.slotNumber;
        if (direct) pickup.reserveToolSlots(toolOrigins.values());
        pickupTicks = 0;
        phase = Phase.TAKE_RESULT;
        return pickup;
    }

    private void bindWindow(Container open) {
        if (open == null || aeGrid() != UnifiedStorageBridge.isAe2MonitorableContainer(open))
            throw new ClickReceipts.Hold("未能确认合成窗口");
        window = open;
        windowId = open.windowId;
    }

    private void expectFill(ContainerSlotAdapter slots, Slot source, List<Slot> targets, int amount) {
        ItemStack stack = source.getStack().copy();
        beforeBurst.put(source, stack.copy());
        if (slots != null && station != null && !portable() && !aeGrid() && slots.playerSlots.contains(source)) {
            if (expectedFill.isEmpty()) fillStart = new FillStart(slots);
            if (fillStart != null) fillStart.remember(beforeBurst.get(source));
        } else fillStart = null;
        for (Slot target : targets) {
            if (target.getHasStack() || !target.isItemValid(stack)
                    || amount > Math.min(stack.getMaxStackSize(), target.getSlotStackLimit()))
                throw new ClickReceipts.Hold("合成格无法接收计划用量，请核对配方");
            ItemStack placed = stack.copy();
            placed.stackSize = amount;
            beforeBurst.put(target, null);
            expectedFill.put(target, placed);
        }
        stack.stackSize -= targets.size() * amount;
        expectedFill.put(source, stack.stackSize == 0 ? null : stack);
    }

    private static boolean fillMatches(Map<Slot, ItemStack> expected) {
        for (var entry : expected.entrySet()) {
            if (!ClickPrediction.same(entry.getKey().getStack(), entry.getValue())) return false;
        }
        return true;
    }

    private Status waitForFill() {
        if (++fillWait >= RECEIPT_TIMEOUT_TICKS)
            throw new ClickReceipts.Hold("填格回执与实际材料不符，请核对背包、合成格和光标");
        return Status.RUNNING;
    }

    private void dispatchNow(Minecraft mc) {
        if (!clicker.tick(mc)) throw new ClickReceipts.Hold("未能确认合成点击，请核对合成格");
    }

    private Status reclaim(Minecraft mc, ContainerSlotAdapter slots, Slot source) {
        if (!clicker.isIdle() || !expectedFill.isEmpty()) return Status.RUNNING;
        // Closing a vanilla table with items still in it can drop them into the world.
        ItemStack pickupOrigin = source.getStack();
        Slot origin = toolOrigins.remove(source);
        List<Slot> destinations = returnSlots(slots, origin, source.getStack());
        if (CraftResultPickup.destinations(destinations, source.getStack()).isEmpty())
            throw new ClickReceipts.Hold("背包放不下合成格内物品，请腾出空间并核对材料和工具");
        if (++cleanupGridRetries > 24)
            throw new ClickReceipts.Hold("合成格反复出现余料，请核对材料和工具");
        pickupTicks = 0;
        var group = origin == null && phase == Phase.CLEANUP_GRID && GuiClickDriver.canBatchMoves(mc)
                ? CraftResultPickup.group(slots.playerSlots, slots.craftGridSlots, source) : null;
        if (group == null) {
            pickup = CraftResultPickup.reclaim(destinations, source);
            pickup.reclaimToStorage = destinations.size() == 1 && slots.storageSlots.contains(destinations.get(0));
            if (origin == null) pickup.reserveToolSlots(toolOrigins.values());
            clicker.enqueueLeftClick(window, source.slotNumber);
        } else {
            pickup = group.receipt();
            for (var cell : group.sources()) {
                clicker.enqueueLeftClick(window, cell.slotNumber);
                clicker.enqueueLeftClick(window, group.destination().slotNumber);
            }
        }
        dispatchNow(mc);
        toolTaken = !pickup.reclaimToStorage && group == null
                && (phase == Phase.CLEAR_GRID || phase == Phase.CLEANUP_GRID
                    && (origin != null || ToolSet1710.hasGtWear(pickupOrigin)))
                ? ClickReceipts.live().confirmation(window) : null;
        toolPlaced = null;
        return Status.RUNNING;
    }

    /** The result click is sent only once. Each later click places a verified cursor stack. */
    private Status confirmPickup(Minecraft mc) {
        if (!clicker.isIdle()) {
            clicker.tick(mc);
            return Status.RUNNING;
        }
        ItemStack cursor = mc.thePlayer.inventory.getItemStack();
        Slot destination = pickup.nextDestination(cursor);
        if (destination != null) {
            clicker.enqueueLeftClick(window, destination.slotNumber);
            dispatchNow(mc);
            if (toolTaken != null) toolPlaced = ClickReceipts.live().confirmation(window);
            pickupTicks = 0;
            return Status.RUNNING;
        }
        return observePickup(cursor);
    }

    Status observePickup(ItemStack cursor) {
        boolean reclaim = phase != Phase.TAKE_RESULT;
        int received = pickup.received(cursor, reclaim);
        ++pickupTicks;
        if (received == 0 && phase == Phase.CLEANUP_GRID && pickupTicks >= SETTLE_TICKS
                && toolTaken != null && toolTaken.accepted() && toolPlaced != null && toolPlaced.accepted()) {
            Slot echo = pickup.returnedToolEcho(cursor);
            if (echo != null) {
                returns.receipts.put(echo, pickup);
                received = 1;
            }
        }
        if (received <= 0) {
            if (pickupTicks < RECEIPT_TIMEOUT_TICKS) return Status.RUNNING;
            throw new ClickReceipts.Hold(reclaim ? "材料或工具回收未确认，请核对背包、光标和合成格"
                    : stage.recipe.primaryOutput.displayName + " 入包或材料消耗未确认，已停止补做，请核对合成格和背包");
        }
        // When every transaction has settled AND the full Shift result, grid deductions,
        // tool/container returns and destinations match, another six ticks cannot add evidence.
        boolean settledShift = received == pickup.limit && (aeGrid()
                || !pickup.direct && shiftConfirmation != null && shiftConfirmation.settled());
        if (!reclaim && !settledShift && pickupTicks < SETTLE_TICKS && (pickup.direct || BatchSafetyPolicy.waitForInventorySync(
                station == null, SETTLE_TICKS - pickupTicks, received * stage.recipe.primaryOutputCount,
                stage.recipe.primaryOutputCount, stage.batches - batchesCompleted, pickup.limit))) return Status.RUNNING;
        if (!reclaim && received > stage.batches - batchesCompleted) {
            int extra = received - (stage.batches - batchesCompleted);
            com.gtnhrts.production.execution.TaskManager.sendChat(RtsI18n.zhEn(
                    "服务器同步可能延迟，额外收到 ", "Possible server delay. Extra output received: ")
                    + stage.recipe.primaryOutput.displayName + " ×" + (long) extra * stage.recipe.primaryOutputCount);
        }
        if (pendingTerminalResult && !reclaim) {
            if (pickup.recordReplenishment(received, terminal)) refreshAfterCraft = true;
            pendingTerminalResult = false;
        }
        pickup.describeReceipt(station == null ? null : station.pos, reclaim, toolOrigins);
        pickup = null;
        shiftConfirmation = null;
        pickupTicks = 0;
        if (reclaim) return Status.RUNNING;
        batchesCompleted += received;
        rejectedFills = 0;
        missingToolTicks = cleanupGridRetries = 0;
        GtnhRtsMod.LOG.info("[CraftStation] Crafted {}x {} (+{} batches, total {}/{})",
                (long) received * stage.recipe.primaryOutputCount, stage.recipe.primaryOutput.displayName,
                received, batchesCompleted, stage.batches);
        fillAttempts = 0;
        triedNeiFillThisBatch = false;
        phase = finishCurrentBatch || batchesCompleted >= stage.batches ? Phase.CLEANUP_GRID : Phase.FILL_GRID;
        return Status.RUNNING;
    }

    /**
     * Bug #120：匹配预期合成产物的同时兼容 GT5u 电动工具的无电变体
     * （在 {@code gregtech:gt.metatool.01} 中，偶数 meta 代表有电状态，而用空电池合成出的无电新工具
     * 其 meta 为 {@code meta + 1}，例如 160 -> 161 电动烙铁）。
     */
    private static boolean matchesCraftOutput(ItemStack stack, ItemKey expected) {
        if (ItemKeyAdapter.stackMatches(stack, expected)) return true;
        if (stack == null || stack.getItem() == null || expected == null) return false;
        if ("gregtech:gt.metatool.01".equals(expected.registryId) && expected.meta >= 100 && (expected.meta % 2 == 0)) {
            String reg = cpw.mods.fml.common.registry.GameData.getItemRegistry().getNameForObject(stack.getItem());
            return "gregtech:gt.metatool.01".equals(reg) && stack.getItemDamage() == expected.meta + 1;
        }
        return false;
    }

    private Container activeContainer(Minecraft mc) {
        if (station == null) {
            return HeadlessContainerHelper.isServerContainerOpen(mc) ? null : mc.thePlayer.inventoryContainer;
        }
        return HeadlessContainerHelper.getOpenServerContainer(mc);
    }

    private ContainerSlotAdapter inspectActive(Minecraft mc, Container open) {
        TileEntity te = station != null && !portable() && !station.isWirelessCraftingStation()
                ? mc.theWorld.getTileEntity(station.pos.x, station.pos.y, station.pos.z)
                : null;
        var slots = ContainerSlotAdapter.inspect(open, station, te);
        if (portable()) slots.playerSlots.removeIf(slot -> walkAction.reservedForGrid(slot.getSlotIndex()));
        return slots;
    }

    /** 根据当前容器排料。无序配方的每份原料各占一格，有序配方保留原有行列。 */
    static List<IngredientSpec> layoutForGrid(List<IngredientSpec> recipeGrid, boolean shaped, int gridSize) {
        if (gridSize >= 9 && recipeGrid.size() <= gridSize) return recipeGrid;
        if (gridSize != 4) return null;

        List<IngredientSpec> slots = new ArrayList<>(Collections.nCopies(4, null));
        int nextSlot = 0;
        for (int i = 0; i < recipeGrid.size(); i++) {
            IngredientSpec ingredient = recipeGrid.get(i);
            if (ingredient == null) continue;
            if (shaped) {
                int row = i / 3;
                int col = i % 3;
                if (row >= 2 || col >= 2) return null;
                slots.set(row * 2 + col, ingredient);
            } else {
                if (nextSlot >= slots.size()) return null;
                slots.set(nextSlot++, ingredient);
            }
        }
        return slots;
    }

    private static boolean matchesSpec(ItemStack stack, IngredientSpec spec) {
        ItemKey key = ItemKeyAdapter.fromStack(stack);
        return key != null && spec.accepts(key);
    }

    private static String dumpGrid(ContainerSlotAdapter slots) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < slots.craftGridSlots.size(); i++) {
            ItemStack gs = slots.craftGridSlots.get(i).getStack();
            if (i > 0) sb.append(", ");
            sb.append(i).append("=").append(gs != null ? (gs.getDisplayName() + "x" + gs.stackSize) : "empty");
        }
        return sb.append("]").toString();
    }

    /** 根据网格或背包中非消耗合成工具的剩余安全耐久，限制单次 Shift 批量合成的最大批次数以免敲碎工具。 */
    private int computeMaxSafeToolBatches(ContainerSlotAdapter slots, IngredientSpec[] targetPattern, int remainingBatches) {
        int maxSafe = Math.min(64, remainingBatches);
        for (int i = 0; i < targetPattern.length; i++) {
            IngredientSpec spec = targetPattern[i];
            if (spec == null || !spec.nonConsumed) continue;
            Slot tool = slots.craftGridSlots.get(i);
            if (!tool.getHasStack() || !matchesSpec(tool.getStack(), spec)
                    || ToolSet1710.isUnusableForCrafting(tool.getStack()))
                tool = findPlayerSlotForSpec(slots, spec);
            // Missing tools are resolved by the normal resupply path. No pickup until a real tool is checked.
            maxSafe = Math.min(maxSafe, tool == null ? 1 : CraftGridBatch.toolUses(tool.getStack()));
        }
        return maxSafe;
    }

    private static int computeMaxOutputBatchesFit(ContainerSlotAdapter slots, ItemKey outputKey, int primaryOutputCount) {
        ItemStack sample = ItemKeyAdapter.toStack(outputKey);
        if (sample == null) return BatchSafetyPolicy.computeMaxOutputBatchesFitInPlayerSlots(
                (int) slots.playerSlots.stream().filter(slot -> !slot.getHasStack()).count(), 0,
                ProductionPlanner.estimateMaxStackSize(outputKey), primaryOutputCount);
        long capacity = 0;
        for (Slot slot : slots.playerSlots) capacity += CraftResultPickup.space(slot, slot.getStack(), sample);
        return (int) Math.min(64, capacity / primaryOutputCount);
    }

    /** 同种材料在九宫格分散为多格时，按整张配方计算本次会用空的背包格。 */
    public static boolean emptiesIngredientSlot(ProductionPlan.PlannedStage stage, ItemStack stack) {
        if (stage.batches != 1 || stack == null || stack.stackSize <= 0 || stack.getItem().hasContainerItem(stack))
            return false;
        var key = ItemKeyAdapter.fromStack(stack);
        return key != null && stack.stackSize <= stage.consumedInputs.getOrDefault(key, 0);
    }

    private static boolean singleBatchFreesAnyPlayerSlot(ContainerSlotAdapter slots, List<IngredientSpec> inputs) {
        if (slots == null || inputs == null) return false;
        for (IngredientSpec sp : inputs) {
            if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed) continue;
            int req = Math.max(1, sp.count);
            for (Slot ps : slots.playerSlots) {
                ItemStack st = ps.getStack();
                if (st != null && st.stackSize > 0 && st.stackSize <= req && matchesSpec(st, sp)) {
                    return true;
                }
            }
        }
        return false;
    }

    static List<Slot> returnSlots(ContainerSlotAdapter slots, Slot origin, ItemStack tool) {
        if (origin != null && (slots.playerSlots.contains(origin) || slots.storageSlots.contains(origin))
                && CraftResultPickup.space(origin, origin.getStack(), tool) >= tool.stackSize) return List.of(origin);
        if (origin != null && origin.inventory != null && slots.storageSlots.contains(origin)) {
            for (Slot candidate : slots.storageSlots) {
                if (candidate.inventory == origin.inventory && ContainerSlotAdapter.isOrdinaryStorageSlot(candidate)
                        && CraftResultPickup.space(candidate, candidate.getStack(), tool) >= tool.stackSize)
                    return List.of(candidate);
            }
        }
        return slots.playerSlots;
    }

    Slot findPlayerSlotForSpec(ContainerSlotAdapter slots, IngredientSpec spec) {
        if (spec.nonConsumed) {
            java.util.function.Predicate<Slot> free = slot -> ProductionInventory.usable(slot.getStack()) > 0;
            Slot borrowed = findBestToolSlotInList(slots.playerSlots, spec, free.and(personalTool.negate()));
            if (borrowed != null) return borrowed;
            Slot adjacent = findBestToolSlotInList(slots.storageSlots, spec);
            return adjacent != null ? adjacent : findBestToolSlotInList(slots.playerSlots, spec, free);
        }
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (ProductionInventory.usable(st) > 0 && matchesSpec(st, spec)) {
                return s;
            }
        }
        // 非消耗合成工具已在上方专用择优分支处理，此处仅针对普通消耗原料检索关联箱子扩展槽位
        for (Slot s : slots.storageSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (matchesSpec(st, spec)) {
                return s;
            }
        }
        return null;
    }

    /** GT 工具优先用完旧的。其它工具沿用原来的耐久保护。 */
    static Slot findBestToolSlotInList(List<Slot> slotList, IngredientSpec spec) {
        return findBestToolSlotInList(slotList, spec, slot -> true);
    }

    private static Slot findBestToolSlotInList(List<Slot> slotList, IngredientSpec spec,
                                               java.util.function.Predicate<Slot> eligible) {
        if (slotList == null) return null;
        Slot best = null;
        long bestScore = -1L;
        for (Slot s : slotList) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (!matchesSpec(st, spec) || ToolSet1710.isUnusableForCrafting(st) || !eligible.test(s)) continue;
            long score = ToolSet1710.hasGtWear(st) ? (long) Integer.MAX_VALUE - ToolSet1710.remainingCraftUses(st)
                    : ToolSet1710.getToolRetentionScore(st);
            if (score > bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    @Override
    public String diagnosticDetail() {
        return "工作台 " + (station == null ? "背包" : station.pos) + " recipe=" + stage.recipe.recipeId
                + " session=" + session.phase() + " phase=" + phase + " batches=" + batchesCompleted + "/" + stage.batches
                + " fillAttempts=" + fillAttempts + " resultWait=" + resultWaitTicks
                + " fillPending=" + (neiPending || !expectedFill.isEmpty()) + " pickupWait=" + pickupTicks
                + " pickupLimit=" + (pickup == null ? 0 : pickup.limit);
    }

    @Override
    public String getStatusText() {
        return session.statusText();
    }

    /** 当前容器会话结束后冻结的实移结果，进行中返回 null。 */
    InteractionResult sessionResult() {
        return session.result();
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (pendingTerminalResult && pickup != null) {
            pickup.reserveUnconfirmedInputs(terminal);
            pendingTerminalResult = false;
        }
        session.cancel(mc);
    }
}
