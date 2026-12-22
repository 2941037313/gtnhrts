package com.gtnhrts.production.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.nei.NeiCraftingOverlayHelper;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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
            int rem = Math.max(1, Math.min(64, remainingBatches));
            int toolCap = Math.max(1, maxSafeToolBatches);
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

        /** 返回实收批数。只有结果仍在且原料未减少时，零入账才允许原地重试。 */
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
    }

    private enum Phase {
        WALK_AND_OPEN,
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
    private int gridReopens;
    private int missingToolTicks;
    private int replacementAtBatch = -1;
    private IngredientSpec missingTool;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private final boolean reuseAlreadyOpen;
    private boolean keepOpenOnDone;

    private Phase phase;
    private int batchesCompleted;
    private int fillAttempts;
    private int resultWaitTicks;
    private int takeResultRetries;
    private boolean triedNeiFillThisBatch;
    private int neiFillSettleTicks;
    private int pendingCraftBeforeCount = -1;
    private int pendingCraftExpectedBatches = 1;
    private static final int SETTLE_TICKS = 6;
    private static final int RECEIPT_TIMEOUT_TICKS = 20;
    private int pickupTicks;
    private int gridItemsBeforePickup;
    private boolean directPickup;
    private Container aeWindow;
    private int aeSyncTicks;
    private boolean terminalUnavailable;
    private int cleanupGridRetries;
    private boolean needsStorageSpace;
    private String failureReason = "";

    public boolean needsStorageSpace() { return needsStorageSpace; }

    private boolean aeGrid() {
        return station != null && station.isAeCraftingStation();
    }

    /** Never restart a stage after placing any materials or claiming a crafting result. */
    public boolean canTryAnotherGrid() {
        return terminalUnavailable && batchesCompleted == 0 && fillAttempts == 0 && pendingCraftBeforeCount < 0;
    }

    public CraftStationAction resumeAfterDeposit() {
        CraftStationAction next = new CraftStationAction(stage, false, keepOpenOnDone).withNextTargetHint(nextTargetHint);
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
        this.reuseAlreadyOpen = reuseAlreadyOpen;
        this.keepOpenOnDone = keepOpenOnDone;
        this.walkAction = station != null ? new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint) : null;
        this.phase = station != null ? Phase.WALK_AND_OPEN : Phase.CLEAR_GRID;
        this.clicker.setFastBurstEnabled(true);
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
        this.keepOpenOnDone = keepOpenOnDone;
    }

    public boolean isKeepOpenOnDone() {
        return keepOpenOnDone;
    }

    public boolean isReusingAlreadyOpen() {
        return reuseAlreadyOpen;
    }

    public WorldStation getStation() {
        return station;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (station != null && !StorageAccessConfig.get().isPublicStationPermitted(station, null)) {
            failureReason = "工作站受保护，已停止交互 @" + station.pos;
            return Status.FAILED;
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        if (station != null && phase != Phase.WALK_AND_OPEN
                && (aeWindow != null ? activeContainer(mc) != aeWindow
                                     : UnifiedStorageBridge.isAe2MonitorableContainer(activeContainer(mc)))) {
            clicker.clear();
            if (phase == Phase.TAKE_RESULT && pendingCraftBeforeCount >= 0) return confirmPickup(mc, null);
            if (failureReason.isEmpty() && batchesCompleted >= stage.batches) return Status.DONE;
            if (failureReason.isEmpty())
                failureReason = RtsI18n.zhEn("AE2 合成窗口已变更，请检查合成格", "AE2 window changed. Check the crafting grid.");
            return Status.FAILED;
        }
        // 尚未点击产物，旧窗口的剩余点击可以丢弃；重开同一工作台后先清点合成格。
        boolean beforeResultClick = phase == Phase.TAKE_RESULT
                && BatchSafetyPolicy.canReopenBeforeResultClick(
                        pendingCraftBeforeCount, pickupTicks, clicker.isIdle());
        if (station != null && (phase == Phase.FILL_GRID || phase == Phase.CLEAR_GRID || beforeResultClick)
                && activeContainer(mc) == null && gridReopens < 2
                && mc.thePlayer.inventory.getItemStack() == null) {
            gridReopens++;
            clicker.clear();
            walkAction = new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint);
            phase = Phase.WALK_AND_OPEN;
            GtnhRtsMod.LOG.info("[CraftStation] Reopening {} before taking output ({}/2)", station.pos, gridReopens);
        }

        switch (phase) {
            case WALK_AND_OPEN: {
                if (reuseAlreadyOpen) {
                    Container already = HeadlessContainerHelper.getOpenServerContainer(mc);
                    if (already != null && aeGrid() == UnifiedStorageBridge.isAe2MonitorableContainer(already)) {
                        ContainerSlotAdapter existingSlots = ContainerSlotAdapter.inspect(already, station, null);
                        if (existingSlots.craftGridSlots.size() >= 9 && existingSlots.craftResultSlot != null) {
                            if (aeGrid()) aeWindow = already;
                            phase = Phase.CLEAR_GRID;
                            return Status.RUNNING;
                        }
                    }
                }
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    terminalUnavailable = aeGrid();
                    failureReason = walkAction.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    if (aeGrid()) {
                        Container open = activeContainer(mc);
                        if (!UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                            terminalUnavailable = true;
                            failureReason = RtsI18n.zhEn("未打开 AE2 合成终端", "Could not open the AE2 crafting terminal.");
                            return Status.FAILED;
                        }
                        aeWindow = open;
                    }
                    phase = Phase.CLEAR_GRID;
                }
                return Status.RUNNING;
            }

            case CLEAR_GRID: {
                // 执行玩家自身背包 2x2 合成（windowId == 0）前，先清空光标并安全关闭残留的外部服务端容器，防止点击包被服务端拒收
                if (BatchSafetyPolicy.requiresClosingOpenServerContainerForInv2x2(
                        station == null,
                        HeadlessContainerHelper.isServerContainerOpen(mc))) {
                    Container lingering = mc.thePlayer.openContainer;
                    if (!clicker.isIdle() || (lingering != null && !clicker.ensureCursorEmpty(mc, lingering))) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.RUNNING;
                }
                Container open = activeContainer(mc);
                if (open == null) {
                    failureReason = "Crafting station GUI closed unexpectedly";
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (aeGrid() && aeSyncTicks++ < 5) return Status.RUNNING;
                ContainerSlotAdapter slots = inspectActive(mc, open);
                if (aeGrid()) {
                    if (slots.craftGridSlots.size() != 9 || slots.craftResultSlot == null) {
                        terminalUnavailable = true;
                        failureReason = RtsI18n.zhEn("需要带九宫格的 AE2 合成终端", "An AE2 terminal with a crafting grid is required.");
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    if (slots.craftGridSlots.stream().anyMatch(Slot::getHasStack)) {
                        terminalUnavailable = true;
                        failureReason = RtsI18n.zhEn("AE2 合成格已有物品，请先清空", "Clear the occupied AE2 crafting grid first.");
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                }
                for (Slot g : slots.craftGridSlots) {
                    if (g.getHasStack()) {
                        if (findPlayerDestinationSlotForOutput(slots, g.getStack()) == null) {
                            needsStorageSpace = true;
                            failureReason = "Inventory full while clearing crafting grid";
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        clicker.enqueueShiftClick(open, g.slotNumber);
                        return Status.RUNNING;
                    }
                }
                if (batchesCompleted >= stage.batches) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                fillAttempts = 0;
                triedNeiFillThisBatch = false;
                neiFillSettleTicks = 0;
                phase = Phase.FILL_GRID;
                return Status.RUNNING;
            }

            case FILL_GRID: {
                Container open = activeContainer(mc);
                if (open == null) {
                    failureReason = "Crafting station GUI closed during grid fill";
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (neiFillSettleTicks > 0) {
                    neiFillSettleTicks--;
                    return Status.RUNNING;
                }
                ContainerSlotAdapter slots = inspectActive(mc, open);
                int gridSize = slots.craftGridSlots.size(); // 2x2 合成格为 4 格，3x3 工作台为 9 格
                if (gridSize == 0 || slots.craftResultSlot == null) {
                    failureReason = "Could not detect crafting grid slots";
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                // 将配方输入（2x2 或 3x3 有序/无序）严格按当前打开容器的实际网格尺寸（4 格或 9 格）对齐映射，消除 2x2 配方在 3x3 工作站内的行跨度错位
                IngredientSpec[] targetPattern = RecipeStep.GridLayoutPolicy.resolveTargetPattern(
                        stage.recipe.craftingGrid, stage.recipe.inputs, stage.recipe.shaped, gridSize);
                if (targetPattern == null) {
                    failureReason = "Recipe " + stage.recipe.recipeId + " does not fit into "
                            + gridSize + "-slot crafting grid";
                    phase = Phase.CLEANUP_GRID;
                    return Status.RUNNING;
                }

                // 在调用 NEI 自动填格或手动摆放原料之前，同时计算 GT 工具安全耐久上限与玩家背包输出容纳上限，
                // 确保 Shift 点击输出槽 craftResultSlot 时绝不会敲爆残血 GT 工具，也绝不会导致不可堆叠/小堆叠产物
                // （maxStackSize == 1 或 16）因放不下而溢出卡死！
                int remainingBatches = Math.max(1, stage.batches - batchesCompleted);
                int maxSafeToolBatches = computeMaxSafeToolBatches(slots, targetPattern, remainingBatches);
                int maxOutputBatchesFit = computeMaxOutputBatchesFit(
                        slots, stage.recipe.primaryOutput, stage.recipe.primaryOutputCount);
                boolean freesSlotOnFill = maxOutputBatchesFit <= 0
                        && singleBatchFreesAnyPlayerSlot(slots, stage.recipe.inputs);
                int safeBatchCap = BatchSafetyPolicy.computeSafeBatchCap(
                        remainingBatches, maxSafeToolBatches, maxOutputBatchesFit, freesSlotOnFill);

                // 若 NEI 已填好合成格（或上一 tick 摆放的原料已产出目标物品）-> 直接取走合成结果！
                ItemStack existingOut = slots.craftResultSlot.getStack();
                if (existingOut != null && matchesCraftOutput(existingOut, stage.recipe.primaryOutput)) {
                    if (maxOutputBatchesFit <= 0) {
                        needsStorageSpace = true;
                        failureReason = "Player inventory full while crafting " + stage.recipe.primaryOutput.displayName;
                        phase = Phase.CLEANUP_GRID;
                        return Status.RUNNING;
                    }
                    prepareTakeResult(slots, targetPattern, safeBatchCap);
                    return Status.RUNNING;
                }

                if (safeBatchCap <= 0) {
                    needsStorageSpace = true;
                    failureReason = "Player inventory full while crafting " + stage.recipe.primaryOutput.displayName;
                    phase = Phase.CLEANUP_GRID;
                    return Status.RUNNING;
                }

                // 极速通道：直接调用 GTNH NEI 原生的 CraftingStationOverlayHandler / DefaultOverlayHandler 自动填格！
                // Bug #11：即便后续批次中非消耗的 GT 工具仍留在合成格内，也允许继续调用 NEI 自动补齐原料，
                // 并将单轮批量严格限制在 safeBatchCap（受工具剩余耐久与背包可用输出空间双重约束！）以内。
                List<Integer> fillOrder = new ArrayList<>(gridSize);
                boolean hasMaterialChoice = false;
                for (int index = 0; index < gridSize; index++) {
                    fillOrder.add(index);
                    hasMaterialChoice |= targetPattern[index] != null && targetPattern[index].hasMaterialChoice();
                }
                if (hasMaterialChoice) {
                    fillOrder.sort(java.util.Comparator.comparingInt(index ->
                            targetPattern[index] == null ? -1 : targetPattern[index].allocationPriority()));
                }
                if (!triedNeiFillThisBatch && station != null && !aeGrid() && !hasMaterialChoice) {
                    triedNeiFillThisBatch = true;
                    boolean hasNearBreakingToolInGrid = false;
                    for (Slot gs : slots.craftGridSlots) {
                        if (gs.getHasStack() && ToolSet1710.isNearBreaking(gs.getStack())) {
                            hasNearBreakingToolInGrid = true;
                            break;
                        }
                    }
                    if (!hasNearBreakingToolInGrid) {
                        int transferred = NeiCraftingOverlayHelper.tryFillViaNei(mc, stage.recipe, safeBatchCap);
                        if (transferred > 0) {
                            neiFillSettleTicks = 1;
                            return Status.RUNNING;
                        }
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
                            if (aeGrid()) clicker.enqueueLeftClick(open, gridSlot.slotNumber);
                            else clicker.enqueueShiftClick(open, gridSlot.slotNumber);
                            return Status.RUNNING;
                        }
                        continue;
                    }
                    // 当前格子已放有匹配原料（或上一批留下的非消耗 GT 合成工具）：
                    // 若工具已接近报废阈值，但背包/箱内已无更健康的替换工具且其耐久仍足以完成单次合成，则允许保留在格内做完最后 1 批
                    if (gridSlot.getHasStack() && matchesSpec(gridSlot.getStack(), spec)) {
                        if (!spec.nonConsumed
                                || !ToolSet1710.isNearBreaking(gridSlot.getStack())
                                || (!hasHealthyToolInPlayerOrStorage(slots, spec)
                                        && ToolSet1710.canCompleteSingleGtContainerCraft(gridSlot.getStack()))) {
                            continue;
                        }
                    }
                    if (gridSlot.getHasStack()) {
                        GtnhRtsMod.LOG.info("[CraftStation] Clearing mismatched item {} from grid[{}] (expected {})",
                                gridSlot.getStack().getDisplayName(), targetGridIndex, spec.label);
                        if (aeGrid()) clicker.enqueueLeftClick(open, gridSlot.slotNumber);
                        else clicker.enqueueShiftClick(open, gridSlot.slotNumber);
                        return Status.RUNNING;
                    }
                    if (fillAttempts >= 40) {
                        failureReason = "Too many attempts filling crafting grid for " + stage.recipe.primaryOutput.displayName;
                        phase = Phase.CLEANUP_GRID;
                        return Status.RUNNING;
                    }
                    Slot playerSrc = null;
                    if (spec.hasMaterialChoice()) {
                        for (ItemKey planned : stage.consumedInputs.keySet()) {
                            if (spec.accepts(planned)) {
                                playerSrc = findPlayerSlotForSpec(slots, IngredientSpec.consumed(planned, 1));
                                if (playerSrc != null) break;
                            }
                        }
                    }
                    if (playerSrc == null) playerSrc = findPlayerSlotForSpec(slots, spec);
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
                            || srcStack.hasTagCompound() || srcStack.getMaxStackSize() <= 1;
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
                            int amtPerSlot = Math.min(directBatch, Math.min(srcStack.getMaxStackSize(),
                                    Math.max(1, srcStack.stackSize / matchingGridSlots.size())));
                            int fillable = Math.min(matchingGridSlots.size(), srcStack.stackSize / amtPerSlot);
                            java.util.List<Slot> subset = matchingGridSlots.subList(0, fillable);
                            for (Slot gs2 : subset) {
                                int gi2 = slots.craftGridSlots.indexOf(gs2);
                                scheduledGridSlots.add(gi2);
                            }
                            fillAttempts += subset.size();
                            usedPlayerSlots.add(playerSrc.slotNumber);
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

                prepareTakeResult(slots, targetPattern, safeBatchCap);
                return Status.RUNNING;
            }

            case TAKE_RESULT: {
                Container open = activeContainer(mc);
                if (open == null) {
                    if (pendingCraftBeforeCount >= 0) {
                        // 关闭窗口不能撤销已经发出的点击。只等背包同步，不重放取货动作。
                        clicker.clear();
                        return confirmPickup(mc, null);
                    }
                    failureReason = "Crafting GUI closed before taking output";
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (pendingCraftBeforeCount >= 0) return confirmPickup(mc, open);
                ContainerSlotAdapter slots = inspectActive(mc, open);
                if (slots.craftResultSlot == null) {
                    failureReason = "Missing crafting result slot";
                    phase = Phase.CLEANUP_GRID;
                    return Status.RUNNING;
                }
                ItemStack out = slots.craftResultSlot.getStack();
                if (out == null || !matchesCraftOutput(out, stage.recipe.primaryOutput)) {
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

                directPickup = aeGrid() || takeResultRetries >= 2 || CraftResultPickup.mayRefillStorage(slots.storageSlots, out);
                if (directPickup) {
                    List<Slot> targets = CraftResultPickup.destinations(slots.playerSlots, out);
                    if (targets.isEmpty()) {
                        // 此处不能退回 Shift 取货，否则背包放不下的成品会进入旁边的箱子。
                        needsStorageSpace = true;
                        failureReason = "Player inventory full while collecting crafted " + stage.recipe.primaryOutput.displayName;
                        phase = Phase.CLEANUP_GRID;
                        return Status.RUNNING;
                    }
                    pendingCraftExpectedBatches = 1;
                    if (aeGrid()) {
                        // CRAFT_SHIFT can consume an entire stack including ME auto-refills.
                        // Wait for the server cursor before ensureCursorEmpty moves the single result.
                        if (!UnifiedStorageBridge.craftOne(open, slots.craftResultSlot)) {
                            failureReason = RtsI18n.zhEn("AE2 终端无法取出合成结果", "AE2 crafting result unavailable.");
                            phase = Phase.CLEANUP_GRID;
                            return Status.RUNNING;
                        }
                    } else {
                        clicker.enqueueLeftClick(open, slots.craftResultSlot.slotNumber);
                        for (Slot target : targets) clicker.enqueueLeftClick(open, target.slotNumber);
                    }
                } else {
                    clicker.enqueueShiftClick(open, slots.craftResultSlot.slotNumber);
                }
                pendingCraftBeforeCount = countOutputInPlayerInv(mc, stage.recipe.primaryOutput);
                gridItemsBeforePickup = CraftResultPickup.gridItems(slots.craftGridSlots);
                pickupTicks = 0;
                return Status.RUNNING;
            }

            case CLEANUP_GRID: {
                Container open = activeContainer(mc);
                if (open == null) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                ContainerSlotAdapter slots = inspectActive(mc, open);
                for (Slot g : slots.craftGridSlots) {
                    if (g.getHasStack()) {
                        boolean noSpace = findPlayerDestinationSlotForOutput(slots, g.getStack()) == null;
                        if (noSpace || ++cleanupGridRetries > 12) {
                            needsStorageSpace |= noSpace && failureReason.isEmpty();
                            failureReason = "Inventory full while clearing crafting grid";
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        if (aeGrid()) clicker.enqueueLeftClick(open, g.slotNumber);
                        else clicker.enqueueShiftClick(open, g.slotNumber);
                        return Status.RUNNING;
                    }
                }
                cleanupGridRetries = 0;
                phase = Phase.CLOSING;
                return Status.RUNNING;
            }

            case CLOSING: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (station != null && open != null) {
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    if (!keepOpenOnDone || !failureReason.isEmpty()) {
                        HeadlessContainerHelper.closeServerContainerSafely(mc);
                    }
                }
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    /** 一次取货只结算一次。正常情况保留原等待时间，仅在实收不足时额外留出同步时间。 */
    private Status confirmPickup(Minecraft mc, Container open) {
        ItemKey output = stage.recipe.primaryOutput;
        int perBatch = Math.max(1, stage.recipe.primaryOutputCount);
        int gained = Math.max(0, countOutputInPlayerInv(mc, output) - pendingCraftBeforeCount);
        int ticksLeft = SETTLE_TICKS - ++pickupTicks;
        // 普通点击只取一批。下一批预览会马上出现，先等服务端确认这一批已入包。
        if (directPickup && ticksLeft > 0) return Status.RUNNING;
        if (BatchSafetyPolicy.waitForInventorySync(station == null, ticksLeft, gained, perBatch,
                stage.batches - batchesCompleted, pendingCraftExpectedBatches)) return Status.RUNNING;

        ContainerSlotAdapter slots = open == null ? null : inspectActive(mc, open);
        boolean resultPresent = slots != null && slots.craftResultSlot != null
                && matchesCraftOutput(slots.craftResultSlot.getStack(), output);
        // ME can refill the matrix with identical inputs. An unchanged preview cannot authorize a retry.
        boolean samePreview = !aeGrid() && resultPresent && CraftResultPickup.gridItems(slots.craftGridSlots) == gridItemsBeforePickup;
        int received = BatchSafetyPolicy.resolveCompletedBatches(gained, perBatch, samePreview);
        if (received == BatchSafetyPolicy.UNCONFIRMED || (!resultPresent && received < pendingCraftExpectedBatches)) {
            if (pickupTicks < RECEIPT_TIMEOUT_TICKS) return Status.RUNNING;
            GtnhRtsMod.LOG.warn("[CraftStation] Unconfirmed output {} at {} (before={}, gained={}, expected={}x{}, direct={})",
                    output, station == null ? "2x2" : station.pos, pendingCraftBeforeCount, gained,
                    pendingCraftExpectedBatches, perBatch, directPickup);
            failureReason = output.displayName + RtsI18n.zhEn(" 未确认入包，已停止补做。请检查背包和合成站旁的容器。",
                    " pickup unconfirmed. Check your inventory and nearby storage before retrying.");
            phase = Phase.CLEANUP_GRID;
            return Status.RUNNING;
        }

        pendingCraftBeforeCount = -1;
        pickupTicks = 0;
        if (received == 0) {
            // 结果仍在，背包没有变化。仅在原界面限次重试。
            if (computeMaxOutputBatchesFit(slots, output, perBatch) <= 0) {
                needsStorageSpace = true;
                failureReason = "Player inventory full while collecting crafted " + output.displayName;
                phase = Phase.CLEANUP_GRID;
            } else if (++takeResultRetries >= 3) {
                failureReason = "Failed to collect crafted output " + output.displayName + " from crafting grid";
                phase = Phase.CLEANUP_GRID;
            }
            resultWaitTicks = 0;
            return Status.RUNNING;
        }

        takeResultRetries = 0;
        batchesCompleted += received;
        missingToolTicks = 0;
        GtnhRtsMod.LOG.info("[CraftStation] Crafted {}x {} (+{} batches, total {}/{})",
                gained, output.displayName, received, batchesCompleted, stage.batches);
        if (batchesCompleted >= stage.batches) {
            phase = Phase.CLEANUP_GRID;
        } else {
            fillAttempts = 0;
            triedNeiFillThisBatch = false;
            neiFillSettleTicks = 0;
            phase = Phase.FILL_GRID;
        }
        return Status.RUNNING;
    }

    private static int countOutputInPlayerInv(Minecraft mc, ItemKey outputKey) {
        int sum = 0;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st != null && matchesCraftOutput(st, outputKey)) {
                sum += st.stackSize;
            }
        }
        return sum;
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

    private void prepareTakeResult(ContainerSlotAdapter slots, IngredientSpec[] pattern, int safeBatchCap) {
        // NEI 填格和手动填格都以眼前网格为准。估算批数只用于等待，结算仍看实收量。
        pendingCraftExpectedBatches = Math.max(1, Math.min(safeBatchCap, countMaxCraftableInGrid(slots, pattern)));
        resultWaitTicks = 0;
        takeResultRetries = 0;
        phase = Phase.TAKE_RESULT;
    }

    /** 按消耗品格子中的最小堆叠数计算一次 Shift 能合成的批数。 */
    private static int countMaxCraftableInGrid(ContainerSlotAdapter slots, IngredientSpec[] targetPattern) {
        if (targetPattern == null) return 1;
        int minStack = Integer.MAX_VALUE;
        int limit = Math.min(targetPattern.length, slots.craftGridSlots.size());
        for (int idx = 0; idx < limit; idx++) {
            IngredientSpec sp = targetPattern[idx];
            if (sp == null || sp.nonConsumed) continue;
            ItemStack st = slots.craftGridSlots.get(idx).getStack();
            if (st == null || st.stackSize <= 0) return 1;
            if (st.stackSize < minStack) minStack = st.stackSize;
        }
        return minStack == Integer.MAX_VALUE ? 1 : minStack;
    }

    private Container activeContainer(Minecraft mc) {
        if (station == null) {
            return mc.thePlayer.inventoryContainer;
        }
        return HeadlessContainerHelper.getOpenServerContainer(mc);
    }

    private ContainerSlotAdapter inspectActive(Minecraft mc, Container open) {
        TileEntity te = station != null && !station.isWirelessCraftingStation()
                ? mc.theWorld.getTileEntity(station.pos.x, station.pos.y, station.pos.z)
                : null;
        return ContainerSlotAdapter.inspect(open, station, te);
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
    private static int computeMaxSafeToolBatches(ContainerSlotAdapter slots, IngredientSpec[] targetPattern, int remainingBatches) {
        int maxSafeToolBatches = Math.max(1, remainingBatches);
        if (targetPattern == null) return maxSafeToolBatches;
        for (IngredientSpec sp : targetPattern) {
            if (sp != null && sp.nonConsumed) {
                Slot existingToolSlot = findPlayerOrGridSlotForTool(slots, sp);
                if (existingToolSlot != null && existingToolSlot.getHasStack()) {
                    int safeUses = ToolSet1710.estimateSafeCraftUses(existingToolSlot.getStack());
                    if (safeUses > 0) {
                        maxSafeToolBatches = Math.min(maxSafeToolBatches, safeUses);
                    } else {
                        maxSafeToolBatches = 1;
                    }
                } else {
                    maxSafeToolBatches = 1;
                }
            }
        }
        return maxSafeToolBatches;
    }

    private static int resolveOutputMaxStackSize(ItemKey outputKey) {
        try {
            ItemStack sample = ItemKeyAdapter.toStack(outputKey);
            if (sample != null && sample.getItem() != null) {
                return Math.max(1, sample.getMaxStackSize());
            }
        } catch (Throwable ignored) {}
        return Math.max(1, ProductionPlanner.estimateMaxStackSize(outputKey));
    }

    private static int computeMaxOutputBatchesFit(ContainerSlotAdapter slots, ItemKey outputKey, int primaryOutputCount) {
        if (slots == null) return 0;
        int outMaxStack = resolveOutputMaxStackSize(outputKey);
        int emptySlots = 0;
        int mergeableSpace = 0;
        for (Slot ps : slots.playerSlots) {
            ItemStack st = ps.getStack();
            if (st == null || st.stackSize <= 0) {
                emptySlots++;
            } else if (outMaxStack > 1 && matchesCraftOutput(st, outputKey)) {
                int slotMax = Math.max(1, st.getMaxStackSize());
                if (st.stackSize < slotMax && !st.hasTagCompound()) {
                    mergeableSpace += (slotMax - st.stackSize);
                }
            }
        }
        return BatchSafetyPolicy.computeMaxOutputBatchesFitInPlayerSlots(
                emptySlots, mergeableSpace, outMaxStack, primaryOutputCount);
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

    private static Slot findPlayerDestinationSlotForOutput(ContainerSlotAdapter slots, ItemStack sample) {
        if (slots == null || sample == null) return null;
        Slot empty = null;
        int maxStack = Math.max(1, sample.getMaxStackSize());
        for (Slot s : slots.playerSlots) {
            ItemStack cur = s.getStack();
            if (cur == null || cur.stackSize <= 0) {
                if (empty == null) empty = s;
            } else if (maxStack > 1
                    && cur.isItemEqual(sample)
                    && ItemStack.areItemStackTagsEqual(cur, sample)
                    && cur.stackSize + sample.stackSize <= maxStack) {
                return s;
            }
        }
        return empty;
    }

    /** 检查玩家背包或匠魂合成站关联箱子槽位中是否存在未濒临损坏的健康替换工具。 */
    private static boolean hasHealthyToolInPlayerOrStorage(ContainerSlotAdapter slots, IngredientSpec spec) {
        if (slots == null || spec == null) return false;
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st != null && st.stackSize > 0 && !ToolSet1710.isNearBreaking(st) && matchesSpec(st, spec)) {
                return true;
            }
        }
        for (Slot s : slots.storageSlots) {
            ItemStack st = s.getStack();
            if (st != null && st.stackSize > 0 && !ToolSet1710.isNearBreaking(st) && matchesSpec(st, spec)) {
                return true;
            }
        }
        return false;
    }

    private static Slot findPlayerOrGridSlotForTool(ContainerSlotAdapter slots, IngredientSpec spec) {
        if (slots == null || spec == null) return null;
        for (Slot gs : slots.craftGridSlots) {
            ItemStack st = gs.getStack();
            // 只要合成格内的工具尚未彻底丧失合成能力（!isUnusableForCrafting），均纳入批次耐久上限核算
            if (st != null && st.stackSize > 0 && matchesSpec(st, spec) && !ToolSet1710.isUnusableForCrafting(st)) {
                return gs;
            }
        }
        return findPlayerSlotForSpec(slots, spec);
    }

    private static Slot findPlayerSlotForSpec(ContainerSlotAdapter slots, IngredientSpec spec) {
        // 优先搜索玩家自身背包，随后再搜索匠魂工作站（Crafting Station）暴露的相邻箱子扩展槽位！
        if (spec.nonConsumed) {
            Slot bestHealthy = findBestToolSlotInList(slots.playerSlots, spec, true);
            if (bestHealthy != null) return bestHealthy;
            bestHealthy = findBestToolSlotInList(slots.storageSlots, spec, true);
            if (bestHealthy != null) return bestHealthy;
            // 无高耐久健康工具时，允许使用仍能完成至少 1 次合成的普通 GT 元工具（单批 safeBatchCap=1 安全用尽）
            Slot fallbackSingle = findBestToolSlotInList(slots.playerSlots, spec, false);
            if (fallbackSingle != null) return fallbackSingle;
            return findBestToolSlotInList(slots.storageSlots, spec, false);
        }
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (matchesSpec(st, spec)) {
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

    /** 在候选槽位列表中按工具保留评分（剩余耐久最高优先）挑选最匹配 {@code spec} 的工具槽位。 */
    private static Slot findBestToolSlotInList(List<Slot> slotList, IngredientSpec spec, boolean requireHealthy) {
        if (slotList == null) return null;
        Slot best = null;
        long bestScore = -1L;
        for (Slot s : slotList) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (requireHealthy) {
                if (ToolSet1710.isNearBreaking(st)) continue;
            } else {
                if (ToolSet1710.isUnusableForCrafting(st)) continue;
            }
            if (!matchesSpec(st, spec)) continue;
            long score = ToolSet1710.getToolRetentionScore(st);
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
                + " phase=" + phase + " batches=" + batchesCompleted + "/" + stage.batches
                + " fillAttempts=" + fillAttempts + " resultWait=" + resultWaitTicks + " retries=" + takeResultRetries;
    }

    @Override
    public String getStatusText() {
        if (phase == Phase.WALK_AND_OPEN && walkAction != null) {
            return walkAction.getStatusText();
        }
        String where = station != null ? station.displayName
                : RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2");
        return RtsI18n.trf("gtnhrts.action.crafting",
                "Crafting on %s (%d/%dx %s)", where, batchesCompleted, stage.batches, stage.recipe.primaryOutput.displayName);
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (walkAction != null) walkAction.cancel(mc);
        clicker.clear();
        HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
