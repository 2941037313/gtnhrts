package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.world.ToolSet1710;
import com.gtnhrts.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.execution.gui.GuiClickDriver;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.util.List;

/**
 * Executes a Crafting Station (3x3 Crafting Table / Tinkers' Crafting Station) or 2x2 inventory crafting stage.
 * Automatically handles OreDictionary matches and preserves GT non-consumed crafting tools (hammer/file/wrench/etc.)
 * by returning them safely to the player's inventory before closing the GUI.
 */
public final class CraftStationAction implements IExecutionStep {
    /**
     * Pure-Java headless-testable batch-cap and result-collection safety rules (zero Minecraft imports).
     * Ensures NEI / direct grid fills never shatter low-durability GT tools, never overflow player inventory
     * on unstackable/small-stack outputs, and never falsely increment {@code batchesCompleted} when
     * {@code craftResultSlot} still holds an uncollected output stack.
     */
    public static final class BatchSafetyPolicy {
        private BatchSafetyPolicy() {}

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

        public static int resolveCompletedBatches(int gainedItems,
                                                  int primaryOutputCount,
                                                  boolean resultSlotStillHasStack) {
            if (gainedItems > 0) {
                int perBatch = Math.max(1, primaryOutputCount);
                return Math.max(1, gainedItems / perBatch);
            }
            if (resultSlotStillHasStack) {
                return 0;
            }
            return 1;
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
    private final WorldStation station; // null means 2x2 player inventory
    private com.gtnhrts.baritone.api.BlockPos3 nextTargetHint;
    private final WalkAndOpenAction walkAction;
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
    private int pendingCraftSettleTicks;
    private int cleanupGridRetries;
    private String failureReason = "";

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

    public CraftStationAction withNextTargetHint(com.gtnhrts.baritone.api.BlockPos3 hint) {
        this.nextTargetHint = hint;
        if (this.walkAction != null) {
            this.walkAction.setNextTargetHint(hint);
        }
        return this;
    }

    public com.gtnhrts.baritone.api.BlockPos3 getNextTargetHint() {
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
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        switch (phase) {
            case WALK_AND_OPEN: {
                if (reuseAlreadyOpen) {
                    Container already = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                    if (already != null) {
                        ContainerSlotAdapter existingSlots = ContainerSlotAdapter.inspect(already, station, null);
                        if (existingSlots.craftGridSlots.size() >= 9 && existingSlots.craftResultSlot != null) {
                            phase = Phase.CLEAR_GRID;
                            return Status.RUNNING;
                        }
                    }
                }
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = walkAction.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    phase = Phase.CLEAR_GRID;
                }
                return Status.RUNNING;
            }

            case CLEAR_GRID: {
                Container open = activeContainer(mc);
                if (open == null) {
                    failureReason = "Crafting station GUI closed unexpectedly";
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                ContainerSlotAdapter slots = inspectActive(mc, open);
                for (Slot g : slots.craftGridSlots) {
                    if (g.getHasStack()) {
                        clicker.enqueueShiftClick(open, g.slotNumber);
                        return Status.RUNNING;
                    }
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
                List<IngredientSpec> pattern = stage.recipe.craftingGrid;
                int gridSize = slots.craftGridSlots.size(); // 4 for 2x2, 9 for 3x3
                if (gridSize == 0 || slots.craftResultSlot == null) {
                    failureReason = "Could not detect crafting grid slots";
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                // Compute BOTH safe tool durability cap AND player inventory output capacity BEFORE calling NEI
                // or filling the grid, so shift-clicking craftResultSlot NEVER shatters a worn GT tool or overflows
                // unstackable/small-stack outputs (maxStackSize == 1 or 16)!
                int remainingBatches = Math.max(1, stage.batches - batchesCompleted);
                int maxSafeToolBatches = computeMaxSafeToolBatches(slots, pattern, remainingBatches);
                int maxOutputBatchesFit = computeMaxOutputBatchesFit(
                        slots, stage.recipe.primaryOutput, stage.recipe.primaryOutputCount);
                boolean freesSlotOnFill = maxOutputBatchesFit <= 0
                        && singleBatchFreesAnyPlayerSlot(slots, stage.recipe.inputs);
                int safeBatchCap = BatchSafetyPolicy.computeSafeBatchCap(
                        remainingBatches, maxSafeToolBatches, maxOutputBatchesFit, freesSlotOnFill);

                // If NEI already filled the grid (or items from an earlier tick already yield the output) -> take result!
                ItemStack existingOut = slots.craftResultSlot.getStack();
                if (existingOut != null && matchesCraftOutput(existingOut, stage.recipe.primaryOutput)) {
                    if (maxOutputBatchesFit <= 0) {
                        failureReason = "Player inventory full while crafting " + stage.recipe.primaryOutput.displayName;
                        phase = Phase.CLEANUP_GRID;
                        return Status.RUNNING;
                    }
                    resultWaitTicks = 0;
                    takeResultRetries = 0;
                    phase = Phase.TAKE_RESULT;
                    return Status.RUNNING;
                }

                if (safeBatchCap <= 0) {
                    failureReason = "Player inventory full while crafting " + stage.recipe.primaryOutput.displayName;
                    phase = Phase.CLEANUP_GRID;
                    return Status.RUNNING;
                }

                // Fast path: invoke GTNH NEI's native CraftingStationOverlayHandler / DefaultOverlayHandler!
                // Bug #11: Allow NEI transfer even on subsequent batches when a non-consumed GT tool remains in the grid,
                // strictly bounded by safeBatchCap (tool durability & player output slot space!).
                if (!triedNeiFillThisBatch && station != null) {
                    triedNeiFillThisBatch = true;
                    boolean hasNearBreakingToolInGrid = false;
                    for (Slot gs : slots.craftGridSlots) {
                        if (gs.getHasStack() && ToolSet1710.isNearBreaking(gs.getStack())) {
                            hasNearBreakingToolInGrid = true;
                            break;
                        }
                    }
                    if (!hasNearBreakingToolInGrid) {
                        int transferred = com.gtnhrts.nei.NeiCraftingOverlayHelper.tryFillViaNei(mc, stage.recipe, safeBatchCap);
                        if (transferred > 0) {
                            pendingCraftExpectedBatches = Math.min(safeBatchCap, transferred);
                            neiFillSettleTicks = 1;
                            return Status.RUNNING;
                        }
                    }
                }

                int directBatch = safeBatchCap;
                int movedThisTick = 0;
                java.util.Set<Integer> scheduledGridSlots = new java.util.HashSet<>();
                java.util.Set<Integer> usedPlayerSlots = new java.util.HashSet<>();
                for (int i = 0; i < pattern.size(); i++) {
                    IngredientSpec spec = pattern.get(i);
                    int targetGridIndex = mapPatternIndexToGrid(i, gridSize);
                    if (targetGridIndex < 0 || targetGridIndex >= gridSize || scheduledGridSlots.contains(targetGridIndex)) {
                        continue;
                    }
                    Slot gridSlot = slots.craftGridSlots.get(targetGridIndex);
                    if (spec == null) {
                        if (gridSlot.getHasStack()) {
                            clicker.enqueueShiftClick(open, gridSlot.slotNumber);
                            return Status.RUNNING;
                        }
                        continue;
                    }
                    // Already populated with matching item (or non-consumed GT tool from previous batch)
                    if (gridSlot.getHasStack() && matchesSpec(gridSlot.getStack(), spec)) {
                        if (!spec.nonConsumed || !ToolSet1710.isNearBreaking(gridSlot.getStack())) {
                            continue;
                        }
                    }
                    if (gridSlot.getHasStack()) {
                        GtnhRtsMod.LOG.info("[CraftStation] Clearing mismatched item {} from grid[{}] (expected {})",
                                gridSlot.getStack().getDisplayName(), targetGridIndex, spec.label);
                        clicker.enqueueShiftClick(open, gridSlot.slotNumber);
                        return Status.RUNNING;
                    }
                    if (fillAttempts >= 40) {
                        failureReason = "Too many attempts filling crafting grid for " + stage.recipe.primaryOutput.displayName;
                        phase = Phase.CLEANUP_GRID;
                        return Status.RUNNING;
                    }
                    Slot playerSrc = findPlayerSlotForSpec(slots, spec);
                    if (playerSrc == null) {
                        if (movedThisTick > 0) {
                            return Status.RUNNING; // Let queued burst finish updating slot counts first
                        }
                        GtnhRtsMod.LOG.error("[CraftStation] Missing {} for grid[{}] (recipe={}, gridFilledSoFar={})",
                                spec.label, targetGridIndex, stage.recipe.recipeId, dumpGrid(slots));
                        failureReason = "Missing crafting ingredient in inventory: " + spec.label;
                        phase = Phase.CLEANUP_GRID;
                        return Status.RUNNING;
                    }
                    ItemStack srcStack = playerSrc.getStack();
                    if (usedPlayerSlots.contains(playerSrc.slotNumber)) {
                        return Status.RUNNING; // Let queued clicks sync updated stack size on this slot first
                    }
                    boolean isNbtOrTool = spec.nonConsumed || srcStack.isItemStackDamageable()
                            || srcStack.hasTagCompound() || srcStack.getMaxStackSize() <= 1;
                    if (!isNbtOrTool) {
                        // Collect ALL empty grid slots that accept this exact stack so we pick up ONCE & distribute!
                        java.util.List<Slot> matchingGridSlots = new java.util.ArrayList<>();
                        for (int j = i; j < pattern.size(); j++) {
                            IngredientSpec sp2 = pattern.get(j);
                            if (sp2 == null || sp2.nonConsumed) continue;
                            int gi2 = mapPatternIndexToGrid(j, gridSize);
                            if (gi2 < 0 || gi2 >= gridSize || scheduledGridSlots.contains(gi2)) continue;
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

                pendingCraftExpectedBatches = Math.max(1, Math.min(safeBatchCap, countMaxCraftableInGrid(slots, pattern, gridSize)));
                resultWaitTicks = 0;
                takeResultRetries = 0;
                phase = Phase.TAKE_RESULT;
                return Status.RUNNING;
            }

            case TAKE_RESULT: {
                Container open = activeContainer(mc);
                if (open == null) {
                    failureReason = "Crafting GUI closed before taking output";
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (pendingCraftSettleTicks > 0) {
                    pendingCraftSettleTicks--;
                    int afterCount = countOutputInPlayerInv(mc, stage.recipe.primaryOutput);
                    int gainedItems = pendingCraftBeforeCount >= 0 ? Math.max(0, afterCount - pendingCraftBeforeCount) : 0;
                    // Early-exit settle as soon as gainedItems > 0; wait full settle budget before fallback!
                    if (gainedItems > 0 || pendingCraftSettleTicks == 0) {
                        ContainerSlotAdapter curSlots = inspectActive(mc, open);
                        boolean outStillPresent = curSlots.craftResultSlot != null
                                && curSlots.craftResultSlot.getHasStack()
                                && matchesCraftOutput(curSlots.craftResultSlot.getStack(), stage.recipe.primaryOutput);
                        int craftedBatches = BatchSafetyPolicy.resolveCompletedBatches(
                                gainedItems, stage.recipe.primaryOutputCount, outStillPresent);
                        pendingCraftBeforeCount = -1;
                        pendingCraftSettleTicks = 0;
                        if (craftedBatches <= 0) {
                            // Never falsely increment batchesCompleted while result stack sits uncollected in craftResultSlot!
                            int fitNow = computeMaxOutputBatchesFit(
                                    curSlots, stage.recipe.primaryOutput, stage.recipe.primaryOutputCount);
                            if (fitNow <= 0) {
                                failureReason = "Player inventory full while collecting crafted "
                                        + stage.recipe.primaryOutput.displayName;
                                phase = Phase.CLEANUP_GRID;
                                return Status.RUNNING;
                            }
                            takeResultRetries++;
                            if (takeResultRetries >= 3) {
                                failureReason = "Failed to collect crafted output "
                                        + stage.recipe.primaryOutput.displayName + " from crafting grid";
                                phase = Phase.CLEANUP_GRID;
                                return Status.RUNNING;
                            }
                            resultWaitTicks = 0;
                            return Status.RUNNING;
                        }
                        takeResultRetries = 0;
                        int perBatch = Math.max(1, stage.recipe.primaryOutputCount);
                        batchesCompleted += craftedBatches;
                        GtnhRtsMod.LOG.info("[CraftStation] Crafted {}x {} (+{} batches, total {}/{})",
                                Math.max(perBatch, gainedItems), stage.recipe.primaryOutput.displayName,
                                craftedBatches, batchesCompleted, stage.batches);
                        if (batchesCompleted >= stage.batches) {
                            phase = Phase.CLEANUP_GRID;
                        } else {
                            fillAttempts = 0;
                            triedNeiFillThisBatch = false;
                            neiFillSettleTicks = 0;
                            phase = Phase.FILL_GRID;
                        }
                    }
                    return Status.RUNNING;
                }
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

                // Shift-click takes ALL craftable batches in the grid in ONE atomic click;
                // on retry #2 fall back to direct cursor pickup + player slot placement!
                pendingCraftBeforeCount = countOutputInPlayerInv(mc, stage.recipe.primaryOutput);
                Slot directDst = (takeResultRetries >= 2) ? findPlayerDestinationSlotForOutput(slots, out) : null;
                if (directDst != null) {
                    clicker.enqueueLeftClick(open, slots.craftResultSlot.slotNumber);
                    clicker.enqueueLeftClick(open, directDst.slotNumber);
                } else {
                    clicker.enqueueShiftClick(open, slots.craftResultSlot.slotNumber);
                }
                pendingCraftSettleTicks = 6;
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
                        if (++cleanupGridRetries > 12) {
                            failureReason = "Inventory full while clearing crafting grid";
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        clicker.enqueueShiftClick(open, g.slotNumber);
                        return Status.RUNNING;
                    }
                }
                cleanupGridRetries = 0;
                phase = Phase.CLOSING;
                return Status.RUNNING;
            }

            case CLOSING: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (station != null && open != null) {
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    if (!keepOpenOnDone || !failureReason.isEmpty()) {
                        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    }
                }
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    private static int countOutputInPlayerInv(Minecraft mc, ItemKey outputKey) {
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && matchesCraftOutput(st, outputKey)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    /**
     * Bug #120: Matches expected crafting output while also accepting GT5u electric tool uncharged variants
     * ({@code gregtech:gt.metatool.01}, where even meta = charged and {@code meta + 1} = uncharged empty tool
     * produced when crafted from an uncharged battery, e.g. 160 -> 161 Electric Soldering Iron).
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

    private static int countMaxCraftableInGrid(ContainerSlotAdapter slots, List<IngredientSpec> pattern, int gridSize) {
        int minStack = Integer.MAX_VALUE;
        for (int i = 0; i < pattern.size(); i++) {
            IngredientSpec sp = pattern.get(i);
            if (sp == null || sp.nonConsumed) continue;
            int idx = mapPatternIndexToGrid(i, gridSize);
            if (idx < 0 || idx >= slots.craftGridSlots.size()) continue;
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
        return com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
    }

    private ContainerSlotAdapter inspectActive(Minecraft mc, Container open) {
        TileEntity te = station != null
                ? mc.theWorld.getTileEntity(station.pos.x, station.pos.y, station.pos.z)
                : null;
        return ContainerSlotAdapter.inspect(open, station, te);
    }

    private static int mapPatternIndexToGrid(int patternIdx, int gridSize) {
        if (gridSize >= 9) return patternIdx;
        // 3x3 pattern (0,1 / 3,4) mapped onto 2x2 inventory grid (0,1 / 2,3)
        int row = patternIdx / 3;
        int col = patternIdx % 3;
        if (row >= 2 || col >= 2) return -1;
        return row * 2 + col;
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

    private static int computeMaxSafeToolBatches(ContainerSlotAdapter slots, List<IngredientSpec> pattern, int remainingBatches) {
        int maxSafeToolBatches = Math.max(1, remainingBatches);
        if (pattern == null) return maxSafeToolBatches;
        for (IngredientSpec sp : pattern) {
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
        return Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(outputKey));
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

    private static Slot findPlayerOrGridSlotForTool(ContainerSlotAdapter slots, IngredientSpec spec) {
        if (slots == null || spec == null) return null;
        for (Slot gs : slots.craftGridSlots) {
            ItemStack st = gs.getStack();
            if (st != null && st.stackSize > 0 && matchesSpec(st, spec) && !ToolSet1710.isNearBreaking(st)) {
                return gs;
            }
        }
        return findPlayerSlotForSpec(slots, spec);
    }

    private static Slot findPlayerSlotForSpec(ContainerSlotAdapter slots, IngredientSpec spec) {
        // Search player inventory first, then any adjacent chest slots exposed by Tinkers' Construct Crafting Station!
        for (Slot s : slots.playerSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (spec.nonConsumed && ToolSet1710.isNearBreaking(st)) continue;
            if (matchesSpec(st, spec)) {
                return s;
            }
        }
        for (Slot s : slots.storageSlots) {
            ItemStack st = s.getStack();
            if (st == null || st.stackSize <= 0) continue;
            if (spec.nonConsumed && ToolSet1710.isNearBreaking(st)) continue;
            if (matchesSpec(st, spec)) {
                return s;
            }
        }
        return null;
    }

    @Override
    public String getStatusText() {
        if (phase == Phase.WALK_AND_OPEN && walkAction != null) {
            return walkAction.getStatusText();
        }
        String where = station != null ? station.displayName
                : com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2");
        return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.crafting",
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
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
