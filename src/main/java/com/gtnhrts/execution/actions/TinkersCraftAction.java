package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.execution.gui.GuiClickDriver;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.tinkers.TinkersRecipeBridge;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Legit Survival execution step for Tinkers' Construct crafting stations:
 * <ul>
 *   <li>{@link RecipeStep.Kind#TIC_STENCIL}: Stencil Table ({@code PatternShaperContainer}, slots 0=blank, 1=output)</li>
 *   <li>{@link RecipeStep.Kind#TIC_PART_BUILDER}: Part Builder ({@code PartCrafterContainer}, slots 0=pattern, 2=mat, 4=output, 5=shard)</li>
 *   <li>{@link RecipeStep.Kind#TIC_TOOL_ASSEMBLY}: Tool Station / Tool Forge ({@code ToolStationContainer}/{@code ToolForgeContainer}, slot 0=output, slots 1..4=parts)</li>
 * </ul>
 */
public final class TinkersCraftAction implements IExecutionStep {
    private enum Phase {
        WALK_AND_OPEN,
        CLEAR_STATION,
        LOAD_INPUTS,
        WAIT_OUTPUT,
        TAKE_OUTPUT,
        CLEANUP_AND_CLOSE
    }

    private final ProductionPlan.PlannedStage stage;
    private final WorldStation station;
    private com.gtnhrts.baritone.api.BlockPos3 nextTargetHint;
    private final WalkAndOpenAction walkAction;
    private final GuiClickDriver clicker = new GuiClickDriver();

    private Phase phase = Phase.WALK_AND_OPEN;
    private int batchesDone = 0;
    private int waitTicks = 0;
    private int partBuilderShardSettleTicks = 0;
    private int missingInputSyncTicks = 0;
    private boolean stencilPacketSent = false;
    private String failureReason = "";

    public TinkersCraftAction(ProductionPlan.PlannedStage stage) {
        this.stage = stage;
        this.station = stage.station;
        this.walkAction = new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint);
    }

    public TinkersCraftAction withNextTargetHint(com.gtnhrts.baritone.api.BlockPos3 hint) {
        this.nextTargetHint = hint;
        if (this.walkAction != null) {
            this.walkAction.setNextTargetHint(hint);
        }
        return this;
    }

    public com.gtnhrts.baritone.api.BlockPos3 getNextTargetHint() {
        return nextTargetHint;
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
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = walkAction.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    phase = Phase.CLEAR_STATION;
                }
                return Status.RUNNING;
            }

            case CLEAR_STATION: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    failureReason = "Tinkers station GUI closed unexpectedly";
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                // Clear any stale items in input slots before loading
                // (for Stencil Table & Part Builder, return directly to player inventory instead of PatternChest!)
                for (int slotIdx : getClearableInputSlots(open)) {
                    Slot s = getSlotSafe(open, slotIdx);
                    if (s != null && s.getHasStack()) {
                        if (stage.recipe.kind == RecipeStep.Kind.TIC_STENCIL
                                || stage.recipe.kind == RecipeStep.Kind.TIC_PART_BUILDER) {
                            Slot directDst = findPlayerSlotForOutput(open, s.getStack());
                            if (directDst != null) {
                                clicker.enqueueLeftClick(open, s.slotNumber);
                                clicker.enqueueLeftClick(open, directDst.slotNumber);
                                return Status.RUNNING;
                            }
                        }
                        clicker.enqueueShiftClick(open, s.slotNumber);
                        return Status.RUNNING;
                    }
                }
                // For Part Builder, also clear any leftover shard (slot 5) or orphaned output (slot 4) so craftedTop resets!
                if (stage.recipe.kind == RecipeStep.Kind.TIC_PART_BUILDER) {
                    Slot shardSlot = getSlotSafe(open, 5);
                    if (shardSlot != null && shardSlot.getHasStack()) {
                        clicker.enqueueShiftClick(open, shardSlot.slotNumber);
                        return Status.RUNNING;
                    }
                    Slot orphanOut = getSlotSafe(open, 4);
                    if (orphanOut != null && orphanOut.getHasStack()) {
                        clicker.enqueueShiftClick(open, orphanOut.slotNumber);
                        return Status.RUNNING;
                    }
                }
                stencilPacketSent = false;
                missingInputSyncTicks = 0;
                waitTicks = 0;
                partBuilderShardSettleTicks = 0;
                phase = Phase.LOAD_INPUTS;
                return Status.RUNNING;
            }

            case LOAD_INPUTS: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    failureReason = "Tinkers station GUI closed during loading";
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }

                RecipeStep.Kind kind = stage.recipe.kind;
                if (kind == RecipeStep.Kind.TIC_STENCIL) {
                    return tickLoadStencil(mc, open);
                } else if (kind == RecipeStep.Kind.TIC_PART_BUILDER) {
                    return tickLoadPartBuilder(mc, open);
                } else if (kind == RecipeStep.Kind.TIC_TOOL_ASSEMBLY) {
                    return tickLoadToolAssembly(mc, open);
                }
                failureReason = "Unsupported Tinkers recipe kind: " + kind;
                return Status.FAILED;
            }

            case WAIT_OUTPUT: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    failureReason = "Tinkers station GUI closed while waiting for output";
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                int outIdx = getOutputSlotIndex();
                Slot outSlot = getSlotSafe(open, outIdx);
                if (outSlot != null && outSlot.getHasStack()) {
                    ItemStack outStack = outSlot.getStack();
                    if (matchesExpectedOutput(outStack)) {
                        waitTicks = 0;
                        phase = Phase.TAKE_OUTPUT;
                        return Status.RUNNING;
                    }
                }
                waitTicks++;
                if (stage.recipe.kind == RecipeStep.Kind.TIC_STENCIL && waitTicks == 8) {
                    // Resend PatternTablePacket once in case server needed a tick after blank pattern arrived
                    ItemStack wantPat = ItemKeyAdapter.toStack(stage.recipe.primaryOutput);
                    TinkersRecipeBridge.sendStencilSelectionPacket(station.pos.x, station.pos.y, station.pos.z, wantPat);
                }
                if (waitTicks > 50) {
                    failureReason = "Timed out waiting for Tinkers output " + stage.recipe.primaryOutput.displayName
                            + " in slot " + outIdx;
                    phase = Phase.CLEANUP_AND_CLOSE;
                }
                return Status.RUNNING;
            }

            case TAKE_OUTPUT: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    failureReason = "Tinkers station GUI closed before taking output";
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }

                int outIdx = getOutputSlotIndex();
                Slot outSlot = getSlotSafe(open, outIdx);
                if (outSlot != null && outSlot.getHasStack() && matchesExpectedOutput(outSlot.getStack())) {
                    // For Stencil Table & Part Builder, avoid shift-clicking output:
                    // - PatternShaperContainer diverts shift-clicks into adjacent Pattern Chest!
                    // - PartCrafterContainer shift-click crafts all planks in slot 2 at once while we track per-batch!
                    Slot directDst = (stage.recipe.kind == RecipeStep.Kind.TIC_STENCIL
                            || stage.recipe.kind == RecipeStep.Kind.TIC_PART_BUILDER)
                            ? findPlayerSlotForOutput(open, outSlot.getStack()) : null;
                    if (directDst != null) {
                        clicker.enqueueLeftClick(open, outSlot.slotNumber);
                        clicker.enqueueLeftClick(open, directDst.slotNumber);
                    } else {
                        clicker.enqueueShiftClick(open, outSlot.slotNumber);
                    }
                    batchesDone++;
                    GtnhRtsMod.LOG.info("[TinkersCraft] Crafted batch {}/{} of {} at {}",
                            batchesDone, stage.batches, stage.recipe.primaryOutput.displayName, station.displayName);

                    // Wait 2 settle ticks after output clicks complete so server syncs any generated shard in slot 5!
                    if (stage.recipe.kind == RecipeStep.Kind.TIC_PART_BUILDER) {
                        partBuilderShardSettleTicks = 2;
                    }

                    if (batchesDone >= stage.batches) {
                        phase = Phase.CLEANUP_AND_CLOSE;
                    } else {
                        // More batches needed
                        waitTicks = 0;
                        missingInputSyncTicks = 0;
                        phase = (stage.recipe.kind == RecipeStep.Kind.TIC_STENCIL) ? Phase.WAIT_OUTPUT : Phase.LOAD_INPUTS;
                    }
                    return Status.RUNNING;
                }

                waitTicks++;
                if (waitTicks > 25) {
                    if (batchesDone >= stage.batches) {
                        phase = Phase.CLEANUP_AND_CLOSE;
                    } else {
                        phase = Phase.LOAD_INPUTS;
                        waitTicks = 0;
                    }
                }
                return Status.RUNNING;
            }

            case CLEANUP_AND_CLOSE: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    if (stage.recipe.kind == RecipeStep.Kind.TIC_PART_BUILDER && partBuilderShardSettleTicks > 0) {
                        partBuilderShardSettleTicks--;
                        return Status.RUNNING;
                    }
                    for (int slotIdx : getClearableInputSlots(open)) {
                        Slot s = getSlotSafe(open, slotIdx);
                        if (s != null && s.getHasStack()) {
                            if (stage.recipe.kind == RecipeStep.Kind.TIC_STENCIL
                                    || stage.recipe.kind == RecipeStep.Kind.TIC_PART_BUILDER) {
                                Slot directDst = findPlayerSlotForOutput(open, s.getStack());
                                if (directDst != null) {
                                    clicker.enqueueLeftClick(open, s.slotNumber);
                                    clicker.enqueueLeftClick(open, directDst.slotNumber);
                                    return Status.RUNNING;
                                }
                            }
                            clicker.enqueueShiftClick(open, s.slotNumber);
                            return Status.RUNNING;
                        }
                    }
                    // Always clear leftover Part Builder shard (slot 5) before closing so craftedTop never stays locked!
                    if (stage.recipe.kind == RecipeStep.Kind.TIC_PART_BUILDER) {
                        Slot shardSlot = getSlotSafe(open, 5);
                        if (shardSlot != null && shardSlot.getHasStack()) {
                            Slot directDst = findPlayerSlotForOutput(open, shardSlot.getStack());
                            if (directDst != null) {
                                clicker.enqueueLeftClick(open, shardSlot.slotNumber);
                                clicker.enqueueLeftClick(open, directDst.slotNumber);
                            } else {
                                clicker.enqueueShiftClick(open, shardSlot.slotNumber);
                            }
                            return Status.RUNNING;
                        }
                    }
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    private Status tickLoadStencil(Minecraft mc, Container open) {
        // PatternShaperContainer: slot 0 = Blank Pattern, slot 1 = Output Wooden Pattern
        Slot blankSlot = getSlotSafe(open, 0);
        if (blankSlot == null) {
            failureReason = "Invalid Stencil Table container (missing slot 0)";
            phase = Phase.CLEANUP_AND_CLOSE;
            return Status.RUNNING;
        }
        int remaining = Math.max(1, stage.batches - batchesDone);
        int inSlot = blankSlot.getHasStack() ? blankSlot.getStack().stackSize : 0;
        if (inSlot < remaining) {
            IngredientSpec blankSpec = stage.recipe.inputs.get(0);
            Slot src = findPlayerSlotMatching(open, blankSpec);
            if (src == null) {
                failureReason = "Missing Blank Pattern in inventory";
                phase = Phase.CLEANUP_AND_CLOSE;
                return Status.RUNNING;
            }
            int move = Math.min(remaining - inSlot, src.getStack().stackSize);
            clicker.enqueueMoveExact(open, src, blankSlot, move);
            return Status.RUNNING;
        }

        if (!stencilPacketSent) {
            ItemStack desiredPattern = ItemKeyAdapter.toStack(stage.recipe.primaryOutput);
            if (desiredPattern == null) {
                failureReason = "Could not reconstruct desired pattern " + stage.recipe.primaryOutput;
                phase = Phase.CLEANUP_AND_CLOSE;
                return Status.RUNNING;
            }
            TinkersRecipeBridge.sendStencilSelectionPacket(station.pos.x, station.pos.y, station.pos.z, desiredPattern);
            stencilPacketSent = true;
            waitTicks = 0;
            phase = Phase.WAIT_OUTPUT;
        }
        return Status.RUNNING;
    }

    private Status tickLoadPartBuilder(Minecraft mc, Container open) {
        // PartCrafterContainer: slot 0 = Top Pattern, slot 2 = Top Material, slot 4 = Output Part, slot 5 = Shard
        if (partBuilderShardSettleTicks > 0) {
            partBuilderShardSettleTicks--;
            return Status.RUNNING;
        }
        Slot outSlot = getSlotSafe(open, 4);
        if (outSlot != null && outSlot.getHasStack() && matchesExpectedOutput(outSlot.getStack())) {
            missingInputSyncTicks = 0;
            waitTicks = 0;
            phase = Phase.TAKE_OUTPUT;
            return Status.RUNNING;
        }
        Slot shardSlot = getSlotSafe(open, 5);
        if (shardSlot != null && shardSlot.getHasStack()) {
            Slot directDst = findPlayerSlotForOutput(open, shardSlot.getStack());
            if (directDst != null) {
                clicker.enqueueLeftClick(open, shardSlot.slotNumber);
                clicker.enqueueLeftClick(open, directDst.slotNumber);
            } else {
                clicker.enqueueShiftClick(open, shardSlot.slotNumber);
            }
            return Status.RUNNING;
        }
        Slot patSlot = getSlotSafe(open, 0);
        Slot matSlot = getSlotSafe(open, 2);
        if (patSlot == null || matSlot == null) {
            failureReason = "Invalid Part Builder container";
            phase = Phase.CLEANUP_AND_CLOSE;
            return Status.RUNNING;
        }

        IngredientSpec patSpec = null;
        IngredientSpec matSpec = null;
        for (IngredientSpec sp : stage.recipe.inputs) {
            if (sp.nonConsumed) patSpec = sp;
            else matSpec = sp;
        }
        if (patSpec == null || matSpec == null) {
            failureReason = "Malformed Part Builder recipe inputs";
            phase = Phase.CLEANUP_AND_CLOSE;
            return Status.RUNNING;
        }

        // 1. Place reusable Wooden Pattern in slot 0 (return wrong pattern directly to player inv instead of PatternChest!)
        if (!patSlot.getHasStack() || !matchesSpec(patSlot.getStack(), patSpec)) {
            if (patSlot.getHasStack()) {
                Slot directDst = findPlayerSlotForOutput(open, patSlot.getStack());
                if (directDst != null) {
                    clicker.enqueueLeftClick(open, patSlot.slotNumber);
                    clicker.enqueueLeftClick(open, directDst.slotNumber);
                } else {
                    clicker.enqueueShiftClick(open, patSlot.slotNumber);
                }
                return Status.RUNNING;
            }
            Slot src = findPlayerOrPatternChestSlotMatching(open, patSpec);
            if (src == null) {
                if (missingInputSyncTicks++ < 8) {
                    return Status.RUNNING;
                }
                failureReason = "Missing Wooden Pattern in inventory: " + patSpec.label;
                phase = Phase.CLEANUP_AND_CLOSE;
                return Status.RUNNING;
            }
            missingInputSyncTicks = 0;
            clicker.enqueueMoveExact(open, src, patSlot, 1);
            return Status.RUNNING;
        }

        // 2. Place exact single-batch material count in slot 2 so shift-click / pickup stays 1:1 per batch
        int wantMat = Math.min(64, matSpec.count);
        int curMat = (matSlot.getHasStack() && matchesSpec(matSlot.getStack(), matSpec)) ? matSlot.getStack().stackSize : 0;
        if (curMat < matSpec.count) {
            if (matSlot.getHasStack() && !matchesSpec(matSlot.getStack(), matSpec)) {
                clicker.enqueueShiftClick(open, matSlot.slotNumber);
                return Status.RUNNING;
            }
            Slot src = findPlayerSlotMatching(open, matSpec);
            if (src == null) {
                if (missingInputSyncTicks++ < 8) {
                    return Status.RUNNING;
                }
                GtnhRtsMod.LOG.warn("[TinkersCraft] PartBuilder missing material label={} alts={} curMat={} open={}",
                        matSpec.label, matSpec.alternatives, curMat, open.getClass().getSimpleName());
                failureReason = "Missing Part Builder material in inventory: " + matSpec.label;
                phase = Phase.CLEANUP_AND_CLOSE;
                return Status.RUNNING;
            }
            missingInputSyncTicks = 0;
            int move = Math.min(wantMat - curMat, src.getStack().stackSize);
            clicker.enqueueMoveExact(open, src, matSlot, move);
            if (curMat + move >= matSpec.count) {
                waitTicks = 0;
                phase = Phase.WAIT_OUTPUT;
            }
            return Status.RUNNING;
        }

        missingInputSyncTicks = 0;
        waitTicks = 0;
        phase = Phase.WAIT_OUTPUT;
        return Status.RUNNING;
    }

    private Status tickLoadToolAssembly(Minecraft mc, Container open) {
        // ToolStationContainer: slot 0 = Output Tool, slots 1..3 = Head/Handle/Accessory
        // ToolForgeContainer:   slot 0 = Output Tool, slots 1..4 = Head/Handle/Accessory/Extra
        List<IngredientSpec> parts = stage.recipe.inputs;
        for (int i = 0; i < parts.size(); i++) {
            int slotIdx = i + 1;
            Slot dst = getSlotSafe(open, slotIdx);
            if (dst == null) {
                failureReason = "Missing Tool Station/Forge input slot " + slotIdx;
                phase = Phase.CLEANUP_AND_CLOSE;
                return Status.RUNNING;
            }
            IngredientSpec spec = parts.get(i);
            if (dst.getHasStack() && matchesSpec(dst.getStack(), spec)) {
                continue;
            }
            if (dst.getHasStack()) {
                clicker.enqueueShiftClick(open, dst.slotNumber);
                return Status.RUNNING;
            }
            Slot src = findPlayerSlotMatching(open, spec);
            if (src == null) {
                failureReason = "Missing Tinkers tool part in inventory: " + spec.label;
                phase = Phase.CLEANUP_AND_CLOSE;
                return Status.RUNNING;
            }
            clicker.enqueueMoveExact(open, src, dst, 1);
            return Status.RUNNING;
        }

        waitTicks = 0;
        phase = Phase.WAIT_OUTPUT;
        return Status.RUNNING;
    }

    private int getOutputSlotIndex() {
        switch (stage.recipe.kind) {
            case TIC_STENCIL:
                return 1;
            case TIC_PART_BUILDER:
                return 4;
            case TIC_TOOL_ASSEMBLY:
            default:
                return 0;
        }
    }

    private List<Integer> getClearableInputSlots(Container open) {
        List<Integer> list = new ArrayList<>();
        switch (stage.recipe.kind) {
            case TIC_STENCIL:
                list.add(0);
                break;
            case TIC_PART_BUILDER:
                list.add(0);
                list.add(1);
                list.add(2);
                list.add(3);
                break;
            case TIC_TOOL_ASSEMBLY: {
                // Always inspect slots 1..4 so 2/3-part tools on a 4-slot Tool Forge clear stale slot 4 parts!
                Slot firstPartSlot = getSlotSafe(open, 1);
                for (int i = 1; i <= 4; i++) {
                    Slot s = getSlotSafe(open, i);
                    if (s != null
                            && !ContainerSlotAdapter.isExcludedEquipmentSlot(s)
                            && !ContainerSlotAdapter.isPlayerInventorySlot(s)
                            && (firstPartSlot == null || s.inventory == firstPartSlot.inventory)) {
                        list.add(i);
                    }
                }
                break;
            }
            default:
                break;
        }
        return list;
    }

    private boolean matchesExpectedOutput(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        if (ItemKeyAdapter.stackMatches(stack, stage.recipe.primaryOutput)) return true;
        // Also accept base registry match for bare ToolCore targets without #tic=...
        ItemKey actual = ItemKeyAdapter.fromStack(stack);
        if (actual == null) return false;
        if (!stage.recipe.primaryOutput.registryId.contains("#tic=") && actual.registryId.contains("#tic=")) {
            String actualBase = actual.registryId.substring(0, actual.registryId.indexOf("#tic="));
            return actualBase.equals(stage.recipe.primaryOutput.registryId);
        }
        return false;
    }

    private static Slot findPlayerSlotForOutput(Container open, ItemStack outStack) {
        if (open == null || outStack == null) return null;
        Slot empty = null;
        for (Object obj : open.inventorySlots) {
            if (!(obj instanceof Slot)) continue;
            Slot s = (Slot) obj;
            if (!ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
            if (!s.isItemValid(outStack)) continue;
            if (!s.getHasStack()) {
                if (empty == null) empty = s;
            } else {
                ItemStack cur = s.getStack();
                if (cur.isItemEqual(outStack) && ItemStack.areItemStackTagsEqual(cur, outStack)
                        && cur.stackSize + outStack.stackSize <= cur.getMaxStackSize()) {
                    return s;
                }
            }
        }
        return empty;
    }

    private static Slot findPlayerSlotMatching(Container open, IngredientSpec spec) {
        for (Object obj : open.inventorySlots) {
            if (!(obj instanceof Slot)) continue;
            Slot s = (Slot) obj;
            if (!ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
            if (s.getHasStack() && matchesSpec(s.getStack(), spec)) {
                return s;
            }
        }
        return null;
    }

    /** Looks up a reusable pattern/template in player inventory OR an adjacent Tinkers Pattern Chest container. */
    private static Slot findPlayerOrPatternChestSlotMatching(Container open, IngredientSpec spec) {
        Slot playerHit = findPlayerSlotMatching(open, spec);
        if (playerHit != null) return playerHit;
        if (open == null) return null;
        String cls = open.getClass().getName();
        if (cls.contains("PartCrafterChest") || cls.contains("PatternShaperChest")) {
            for (Object obj : open.inventorySlots) {
                if (!(obj instanceof Slot)) continue;
                Slot s = (Slot) obj;
                if (ContainerSlotAdapter.isPlayerInventorySlot(s)) continue;
                if (s.inventory != null && s.inventory.getClass().getName().contains("PatternChest")
                        && s.getHasStack() && matchesSpec(s.getStack(), spec)) {
                    return s;
                }
            }
        }
        return null;
    }

    private static boolean matchesSpec(ItemStack stack, IngredientSpec spec) {
        if (stack == null || spec == null) return false;
        for (ItemKey alt : spec.alternatives) {
            if (ItemKeyAdapter.stackMatches(stack, alt)) return true;
        }
        return false;
    }

    private static Slot getSlotSafe(Container open, int idx) {
        if (open == null || idx < 0 || idx >= open.inventorySlots.size()) return null;
        Object o = open.inventorySlots.get(idx);
        return o instanceof Slot ? (Slot) o : null;
    }

    @Override
    public String getStatusText() {
        return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.tic_craft",
                "Tinkers %s -> %s (%d/%d)", station.displayName, stage.recipe.primaryOutput.displayName,
                batchesDone, stage.batches);
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        walkAction.cancel(mc);
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
