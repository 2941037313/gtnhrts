package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.world.StorageAccessConfig;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.compat.tinkers.TinkersUpgrade;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.ToolReplacement;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * 匠魂（Tinkers' Construct）系列工作站的合法生存执行步骤：
 * <ul>
 *   <li>{@link RecipeStep.Kind#TIC_STENCIL}：模具桌 Stencil Table（{@code PatternShaperContainer}，槽位 0=空白模具，1=成品木模具）</li>
 *   <li>{@link RecipeStep.Kind#TIC_PART_BUILDER}：部件加工台 Part Builder（{@code PartCrafterContainer}，槽位 0=模具，2=材料，4=成品部件，5=边角料碎片）</li>
 *   <li>{@link RecipeStep.Kind#TIC_TOOL_ASSEMBLY}：工具站 / 工具锻造台（{@code ToolStationContainer}/{@code ToolForgeContainer}，槽位 0=成品工具，槽位 1..4=各部件）</li>
 * </ul>
 */
public final class TinkersCraftAction implements IExecutionStep {
    private enum Phase {
        WALK_AND_OPEN,
        CLEAR_STATION,
        LOAD_INPUTS,
        WAIT_OUTPUT,
        TAKE_OUTPUT,
        VERIFY_OUTPUT,
        CLEANUP_AND_CLOSE
    }

    private final ProductionPlan.PlannedStage stage;
    private final ToolReplacement upgrade;
    private int upgradeReturnSlot = -1;
    private final WorldStation station;
    private BlockPos3 nextTargetHint;
    private final WalkAndOpenAction walkAction;
    private final GuiClickDriver clicker = new GuiClickDriver();

    private Phase phase = Phase.WALK_AND_OPEN;
    private int batchesDone = 0;
    private int beforePickup, pendingAmount, cleanupTicks;
    private boolean storageBlocked, triedOffload;
    private Container pickupWindow;

    public boolean needsStorageSpace() {
        return storageBlocked && !triedOffload;
    }

    public TinkersCraftAction resumeAfterDeposit() {
        TinkersCraftAction next = new TinkersCraftAction(stage).withNextTargetHint(nextTargetHint);
        next.batchesDone = batchesDone;
        next.triedOffload = true;
        return next;
    }

    private int countOutput(Minecraft mc) {
        int count = 0;
        for (ItemStack stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (stack != null && matchesExpectedOutput(stack)) count += stack.stackSize;
        }
        return count;
    }
    private int waitTicks = 0;
    private int partBuilderShardSettleTicks = 0;
    private int missingInputSyncTicks = 0;
    private boolean stencilPacketSent = false;
    private String failureReason = "";

    public TinkersCraftAction(ProductionPlan.PlannedStage stage) {
        this.stage = stage;
        this.upgrade = ToolReplacement.read(stage.recipe.primaryOutput, stage.recipe.recipeId);
        this.station = stage.station;
        this.walkAction = new WalkAndOpenAction(station.pos, station.displayName, nextTargetHint);
    }

    public TinkersCraftAction withNextTargetHint(BlockPos3 hint) {
        this.nextTargetHint = hint;
        if (this.walkAction != null) {
            this.walkAction.setNextTargetHint(hint);
        }
        return this;
    }

    public BlockPos3 getNextTargetHint() {
        return nextTargetHint;
    }

    public ToolReplacement replacement() {
        return upgrade;
    }

    public WorldStation getStation() {
        return station;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (ToolReplacement.isReplacement(stage.recipe.recipeId) && (upgrade == null || stage.batches != 1)) {
            failureReason = RtsI18n.zhEn("换件订单无效，请重新选择工具。", "Invalid upgrade. Select the tool again.");
            return Status.FAILED;
        }
        if (station != null && !StorageAccessConfig.get().isPublicStationPermitted(station, null)) {
            failureReason = "工作站受保护，已停止交互 @" + station.pos;
            return Status.FAILED;
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        if (phase == Phase.CLEAR_STATION || phase == Phase.CLEANUP_AND_CLOSE) {
            if (++cleanupTicks > 160) {
                storageBlocked = false;
                failureReason = RtsI18n.zhEn("匠魂工作站清理超时，请检查背包与输入槽。", "Tinkers cleanup timed out. Check inventory and inputs.");
                return Status.FAILED;
            }
        } else cleanupTicks = 0;

        switch (phase) {
            case WALK_AND_OPEN: {
                if (upgrade == null && ProductionInventory.freeSlots(mc) == 0 && !triedOffload) {
                    storageBlocked = true;
                    failureReason = RtsI18n.zhEn("匠魂工作站需要空位收取产物。", "Free space for Tinkers output.");
                    return Status.FAILED;
                }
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
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    failureReason = "Tinkers station GUI closed unexpectedly";
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                // 装料前先清理输入槽内残留的旧物品
                // （对于模具桌与部件加工台，直接退回玩家背包，绝不误塞进旁边的模具箱 PatternChest！）
                for (int slotIdx : getClearableInputSlots(open)) {
                    Slot s = getSlotSafe(open, slotIdx);
                    if (s != null && s.getHasStack()) {
                        if (upgrade != null) {
                            failureReason = RtsI18n.zhEn("换件工作站已有物品，请先清空。", "Empty the occupied station before upgrading.");
                            HeadlessContainerHelper.closeServerContainerSafely(mc);
                            return Status.FAILED;
                        }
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
                // 对于部件加工台，一并清走残留碎片（5 号槽）或孤立成品（4 号槽），使内部 craftedTop 标志位正常重置！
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
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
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
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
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
                // PartBuilderLogic recalculates on setInventorySlotContents. Right-clicking
                // more blocks into the same slot only increments the stack on some servers.
                if (stage.recipe.kind == RecipeStep.Kind.TIC_PART_BUILDER && waitTicks == 6
                        && outSlot != null && !outSlot.getHasStack()) {
                    Slot material = getSlotSafe(open, 2);
                    if (material != null && material.getHasStack() && material.canTakeStack(mc.thePlayer)
                            && material.isItemValid(material.getStack()) && stage.recipe.inputs.stream().anyMatch(
                            spec -> !spec.nonConsumed && material.getStack().stackSize >= spec.count
                                    && matchesSpec(material.getStack(), spec))) {
                        clicker.enqueueLeftClick(open, material.slotNumber);
                        clicker.enqueueLeftClick(open, material.slotNumber);
                        return Status.RUNNING;
                    }
                }
                if (stage.recipe.kind == RecipeStep.Kind.TIC_STENCIL && waitTicks == 8) {
                    // 若服务端在收到空白模具后延迟了一 tick，补发一次 PatternTablePacket 确保模具选型生效
                    ItemStack wantPat = ItemKeyAdapter.toStack(stage.recipe.primaryOutput);
                    TinkersRecipeBridge.sendStencilSelectionPacket(station.pos.x, station.pos.y, station.pos.z, wantPat);
                }
                if (waitTicks > 50) {
                    failureReason = RtsI18n.zhEn("匠魂工作站等待产物超时，预期 ", "Tinkers station timed out waiting for ")
                            + stage.recipe.primaryOutput.displayName + RtsI18n.zhEn("，实际 ", ", found ")
                            + (outSlot == null || !outSlot.getHasStack() ? RtsI18n.zhEn("空槽", "empty slot")
                            : outSlot.getStack().getDisplayName());
                    phase = Phase.CLEANUP_AND_CLOSE;
                }
                return Status.RUNNING;
            }

            case TAKE_OUTPUT: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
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
                if (outSlot == null || !outSlot.getHasStack() || !matchesExpectedOutput(outSlot.getStack())) {
                    if (++waitTicks <= 40) return Status.RUNNING;
                    failureReason = RtsI18n.zhEn("匠魂工作站产物已变化。", "Tinkers output changed before pickup.");
                    phase = Phase.CLEANUP_AND_CLOSE;
                    return Status.RUNNING;
                }
                ItemStack output = outSlot.getStack();
                Slot dst = upgrade == null ? findPlayerSlotForOutput(open, output) : returnSlot(open, output);
                if (dst == null) {
                    storageBlocked = upgrade == null;
                    failureReason = RtsI18n.zhEn("背包放不下匠魂产物。", "No room for Tinkers output.");
                    phase = Phase.CLEANUP_AND_CLOSE;
                    return Status.RUNNING;
                }
                beforePickup = countOutput(mc);
                pendingAmount = Math.max(1, output.stackSize);
                pickupWindow = open;
                clicker.enqueueLeftClick(open, outSlot.slotNumber);
                clicker.enqueueLeftClick(open, dst.slotNumber);
                waitTicks = 0;
                phase = Phase.VERIFY_OUTPUT;
                return Status.RUNNING;
            }
            case VERIFY_OUTPUT: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != pickupWindow || ++waitTicks > 100) {
                    clicker.clear();
                    failureReason = RtsI18n.zhEn("未确认匠魂产物入包，请检查工作站。", "Tinkers pickup unconfirmed. Check the station.");
                    return Status.FAILED;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (waitTicks < 5 || countOutput(mc) - beforePickup < pendingAmount) return Status.RUNNING;
                batchesDone++;
                triedOffload = false;
                waitTicks = missingInputSyncTicks = 0;
                if (stage.recipe.kind == RecipeStep.Kind.TIC_PART_BUILDER) partBuilderShardSettleTicks = 2;
                phase = batchesDone >= stage.batches ? Phase.CLEANUP_AND_CLOSE
                        : stage.recipe.kind == RecipeStep.Kind.TIC_STENCIL ? Phase.WAIT_OUTPUT : Phase.LOAD_INPUTS;
                return Status.RUNNING;
            }
            case CLEANUP_AND_CLOSE: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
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
                    // 关闭界面前务必清走部件加工台残留的材料碎片（5 号槽），防止 craftedTop 保持锁死状态！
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
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    private Status tickLoadStencil(Minecraft mc, Container open) {
        // PatternShaperContainer：0 号槽 = 空白模具，1 号槽 = 输出木模具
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
        // PartCrafterContainer：0 号槽 = 顶部模具，2 号槽 = 顶部材料，4 号槽 = 输出部件，5 号槽 = 剩余碎片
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

        // Fill the material first. Installing the pattern last recalculates with a complete batch.
        int curMat = (matSlot.getHasStack() && matchesSpec(matSlot.getStack(), matSpec)) ? matSlot.getStack().stackSize : 0;
        if (patSlot.getHasStack() ? !matchesSpec(patSlot.getStack(), patSpec) : curMat >= matSpec.count) {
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

        // 2. 向 2 号槽精确放入单批所需的材料数量，确保每次拾取严格对应 1:1 单批次
        int wantMat = Math.min(64, matSpec.count);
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
            if (patSlot.getHasStack() && curMat + move >= matSpec.count) {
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
        // ToolStationContainer：0 号槽 = 成品工具，1..3 号槽 = 头部 / 手柄 / 绑定结
        // ToolForgeContainer：  0 号槽 = 成品工具，1..4 号槽 = 头部 / 手柄 / 附件 / 额外大件
        List<IngredientSpec> parts = stage.recipe.inputs;
        for (int i = 0; i < parts.size(); i++) {
            boolean original = upgrade != null && i == 0;
            int slotIdx = upgrade != null && i == 1 ? upgrade.inputSlot() : i + 1;
            Slot dst = getSlotSafe(open, slotIdx);
            if (dst == null || ContainerSlotAdapter.isPlayerInventorySlot(dst)) {
                failureReason = "Missing Tool Station/Forge input slot " + slotIdx;
                phase = Phase.CLEANUP_AND_CLOSE;
                return Status.RUNNING;
            }
            IngredientSpec spec = parts.get(i);
            if (dst.getHasStack() && matchesSpec(dst.getStack(), spec)
                    && (!original || upgrade.before().equals(TinkersUpgrade.fingerprint(dst.getStack())))) {
                continue;
            }
            if (dst.getHasStack()) {
                if (upgrade != null) {
                    failureReason = RtsI18n.zhEn("工作站输入改变，已停止换件。", "Station inputs changed. Upgrade stopped.");
                    phase = Phase.CLEANUP_AND_CLOSE;
                    return Status.RUNNING;
                }
                clicker.enqueueShiftClick(open, dst.slotNumber);
                return Status.RUNNING;
            }
            Slot src = original ? findOriginal(open, spec) : findPlayerSlotMatching(open, spec);
            if (src == null) {
                failureReason = original
                        ? RtsI18n.zhEn("未找到原工具，或工具状态已改变。请重新选择。", "Original tool changed or missing. Select it again.")
                        : "Missing Tinkers tool part in inventory: " + spec.label;
                phase = Phase.CLEANUP_AND_CLOSE;
                return Status.RUNNING;
            }
            if (original) upgradeReturnSlot = src.slotNumber;
            clicker.enqueueMoveExact(open, src, dst, 1);
            return Status.RUNNING;
        }

        waitTicks = 0;
        phase = Phase.WAIT_OUTPUT;
        return Status.RUNNING;
    }

    // 有两把连强化和名字都相同的工具时，优先取玩家选中的背包格。
    private Slot findOriginal(Container open, IngredientSpec spec) {
        Slot matching = null;
        for (Object obj : open.inventorySlots) {
            if (!(obj instanceof Slot slot) || !ContainerSlotAdapter.isPlayerInventorySlot(slot)) continue;
            if (!matchesSpec(slot.getStack(), spec) || !upgrade.before().equals(TinkersUpgrade.fingerprint(slot.getStack()))) continue;
            if (slot.getSlotIndex() == upgrade.inventorySlot()) return slot;
            matching = slot;
        }
        return matching;
    }

    private Slot returnSlot(Container open, ItemStack result) {
        Slot source = getSlotSafe(open, upgradeReturnSlot);
        if (source != null && ContainerSlotAdapter.isPlayerInventorySlot(source)
                && !source.getHasStack() && source.isItemValid(result)) return source;
        return findPlayerSlotForOutput(open, result);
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
                // 始终检查全部 1..4 号槽，确保在 4 槽工具锻造台上组装 2/3 部件工具时清干净 4 号槽遗留的旧部件！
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
        if (upgrade != null) {
            return upgrade.result().equals(ItemKeyAdapter.fromStack(stack))
                    && upgrade.after().equals(TinkersUpgrade.fingerprint(stack));
        }
        // 通过 TinkersRecipeBridge 深度核验组装成品工具的 InfiTool 各部件材质 ID 是否与 #tic=... 目标完全一致
        if (TinkersRecipeBridge.matchesAssembledToolOutput(stack, stage.recipe.primaryOutput)) return true;
        // 对于不带 #tic=... 材质后缀的裸 ToolCore 目标，同时兼容基础注册名匹配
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
            if (!s.isItemValid(outStack) || outStack.stackSize > s.getSlotStackLimit()) continue;
            if (!s.getHasStack()) {
                if (empty == null) empty = s;
            } else {
                ItemStack cur = s.getStack();
                if (cur.isItemEqual(outStack) && ItemStack.areItemStackTagsEqual(cur, outStack)
                        && cur.stackSize + outStack.stackSize <= Math.min(cur.getMaxStackSize(), s.getSlotStackLimit())) {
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

    /** 在玩家背包或相邻的匠魂模具箱（Pattern Chest）容器中查找可复用的木模具/模板。 */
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
        clicker.clear();
        walkAction.cancel(mc);
        HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
