package com.gtnhrts.execution.actions;

import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.IFluidContainerItem;

/**
 * Walks the player legitimately via Baritone until within vanilla reach of {@code targetPos},
 * aims at a visible face of the block, right-clicks it, and waits for its Container GUI to open.
 */
public final class WalkAndOpenAction implements IExecutionStep {
    private enum Phase {
        INIT,
        WALKING,
        OPENING,
        WAITING_GUI
    }

    private final BlockPos3 targetPos;
    private final String label;
    private Phase phase = Phase.INIT;
    private int waitTicks;
    private int openSettleTicks;
    private int openRetries;
    private boolean triedAdjacentFallback;
    private java.util.List<BlockPos3> vantageCandidates = null;
    private int vantageIndex = 0;
    private String failureReason = "";

    public WalkAndOpenAction(BlockPos3 targetPos, String label) {
        this.targetPos = targetPos;
        this.label = label;
    }

    public BlockPos3 getTargetPos() {
        return targetPos;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Player not in world";
            return Status.FAILED;
        }

        switch (phase) {
            case INIT: {
                // Close any unrelated server container first before walking (never closes RTS BuilderScreen!)
                com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                InputOverrideHandler.AimHit directHit = InputOverrideHandler.findReachableBlockHit(mc, targetPos);
                if (directHit != null) {
                    phase = Phase.OPENING;
                    return Status.RUNNING;
                }
                BaritoneEngine.get().setGoalAndPath(new Goals.GoalGetToBlock(targetPos));
                phase = Phase.WALKING;
                return Status.RUNNING;
            }

            case WALKING: {
                InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, targetPos);
                if (hit != null) {
                    BaritoneEngine.get().cancel();
                    phase = Phase.OPENING;
                    return Status.RUNNING;
                }
                BaritoneEngine.State st = BaritoneEngine.get().getState();
                if (st == BaritoneEngine.State.ARRIVED) {
                    // Check reach once arrived
                    if (InputOverrideHandler.findReachableBlockHit(mc, targetPos) != null) {
                        phase = Phase.OPENING;
                        return Status.RUNNING;
                    }
                    // Bug #89: Try multiple ranked line-of-sight vantage tiles (ground-level preferred!) before failing
                    BlockPos3 nextVantage = popNextVantage(mc, true);
                    if (nextVantage != null) {
                        BaritoneEngine.get().setGoalAndPath(Goals.block(nextVantage));
                        return Status.RUNNING;
                    }
                    if (!triedAdjacentFallback) {
                        triedAdjacentFallback = true;
                        BaritoneEngine.get().setGoalAndPath(new Goals.GoalAdjacentBlock(targetPos));
                        return Status.RUNNING;
                    }
                    failureReason = "Arrived near " + label + " @" + targetPos + " but block face is obstructed";
                    return Status.FAILED;
                }
                if (st == BaritoneEngine.State.FAILED) {
                    BlockPos3 nextVantage = popNextVantage(mc, false);
                    if (nextVantage != null) {
                        BaritoneEngine.get().setGoalAndPath(Goals.block(nextVantage));
                        return Status.RUNNING;
                    }
                    if (!triedAdjacentFallback) {
                        triedAdjacentFallback = true;
                        BaritoneEngine.get().setGoalAndPath(new Goals.GoalAdjacentBlock(targetPos));
                        return Status.RUNNING;
                    }
                    failureReason = "Cannot path to " + label + " @" + targetPos + ": "
                            + BaritoneEngine.get().getLastFailureReason();
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case OPENING: {
                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, targetPos);
                if (aim == null) {
                    // Drifted out of reach; repath
                    BaritoneEngine.get().setGoalAndPath(new Goals.GoalGetToBlock(targetPos));
                    phase = Phase.WALKING;
                    return Status.RUNNING;
                }
                selectSafeInteractionHotbarSlot(mc);
                com.gtnhrts.execution.HeadlessContainerHelper.markAutoContainerOpenRequested();
                BaritoneEngine.get().input().rightClickBlockNow(mc, aim);
                waitTicks = 0;
                openSettleTicks = 0;
                phase = Phase.WAITING_GUI;
                return Status.RUNNING;
            }

            case WAITING_GUI: {
                if (com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    // Wait briefly after S2DPacketOpenWindow so S30PacketWindowItems / MUI sync populates slots
                    openSettleTicks++;
                    if (openSettleTicks >= 3) {
                        return Status.DONE;
                    }
                    return Status.RUNNING;
                }
                openSettleTicks = 0;
                waitTicks++;
                if (waitTicks > 30) {
                    openRetries++;
                    if (openRetries >= 3) {
                        failureReason = "Timed out opening GUI of " + label + " @" + targetPos;
                        return Status.FAILED;
                    }
                    // Bug #57 / #89 / #90: If clicking from a borderline distance/angle didn't open the GUI, step to a closer vantage!
                    BlockPos3 nextVantage = popNextVantage(mc, true);
                    if (nextVantage != null) {
                        BaritoneEngine.get().setGoalAndPath(Goals.block(nextVantage));
                        phase = Phase.WALKING;
                        return Status.RUNNING;
                    }
                    phase = Phase.OPENING;
                }
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private BlockPos3 popNextVantage(Minecraft mc, boolean excludeCurrentFeet) {
        if (vantageCandidates == null) {
            vantageCandidates = InputOverrideHandler.findLineOfSightStandCandidates(mc, targetPos, excludeCurrentFeet);
            vantageIndex = 0;
        }
        if (vantageIndex < vantageCandidates.size() && vantageIndex < 6) {
            return vantageCandidates.get(vantageIndex++);
        }
        return null;
    }

    @Override
    public String getStatusText() {
        switch (phase) {
            case WALKING: return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.walking", "Walking to %s @%s", label, targetPos);
            case OPENING: return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.opening", "Opening %s", label);
            case WAITING_GUI: return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.waiting_gui", "Waiting for %s GUI", label);
            default: return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.preparing", "Preparing to visit %s", label);
        }
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        BaritoneEngine.get().cancel();
        if (phase == Phase.WAITING_GUI || phase == Phase.OPENING) {
            com.gtnhrts.execution.HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        }
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
    }

    /**
     * Avoids right-clicking a GT machine / multiblock hatch while holding a wrench, screwdriver,
     * soft mallet, fluid container, or placeable block (which could rotate/wrench/place instead of opening GUI).
     * Syncs hotbar selection via {@code updateController()} (C09PacketHeldItemChange) before clicking.
     */
    private static void selectSafeInteractionHotbarSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return;
        int cur = mc.thePlayer.inventory.currentItem;
        ItemStack held = (cur >= 0 && cur < 9) ? mc.thePlayer.inventory.mainInventory[cur] : null;
        if (!isRiskyRightClickItem(held)) {
            return;
        }
        int bestSlot = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null) {
                bestSlot = i;
                break;
            }
            if (bestSlot < 0 && !isRiskyRightClickItem(st)) {
                bestSlot = i;
            }
        }
        if (bestSlot >= 0 && bestSlot != cur) {
            mc.thePlayer.inventory.currentItem = bestSlot;
            if (mc.playerController != null) {
                mc.playerController.updateController();
            }
            return;
        }
        // Bug #100: If all 9 hotbar slots hold risky tools/blocks, swap a safe/empty slot from main inventory (9..35) to slot 8!
        if (bestSlot < 0) {
            for (int i = 9; i < 36; i++) {
                ItemStack st = mc.thePlayer.inventory.mainInventory[i];
                if (st == null || !isRiskyRightClickItem(st)) {
                    com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, 8);
                    mc.thePlayer.inventory.currentItem = 8;
                    if (mc.playerController != null) {
                        mc.playerController.updateController();
                    }
                    return;
                }
            }
        }
    }

    private static boolean isRiskyRightClickItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        if (stack.getItem() instanceof ItemBlock) return true;
        if (com.gtnhrts.compat.BackpackStorageBridge.isAnyBackpackItem(stack)) return true;
        // Bug #100: GT5u MetaGeneratedItem (gt.metaitem.01/.02/.03) implements IFluidContainerItem globally even for
        // dusts/ingots/ores/molds! Only treat actual fluid-bearing or empty fluid containers as risky right-click items!
        if (com.gtnhrts.recipe.ItemKeyAdapter.getContainedFluid(stack) != null
                || com.gtnhrts.recipe.ItemKeyAdapter.isEmptyFluidContainer(stack)) {
            return true;
        }
        if (stack.getItem() instanceof net.minecraft.item.ItemFlintAndSteel
                || stack.getItem() instanceof net.minecraft.item.ItemFireball
                || stack.getItem() instanceof net.minecraft.item.ItemBucket
                || stack.getItem() instanceof net.minecraft.item.ItemHoe
                || stack.getItem() instanceof net.minecraft.item.ItemShears
                || stack.getItem() instanceof net.minecraft.item.ItemFishingRod) {
            return true;
        }
        try {
            if (FluidContainerRegistry.isContainer(stack)) return true;
        } catch (Throwable ignored) {}
        String cls = stack.getItem().getClass().getName().toLowerCase();
        if (cls.contains("metageneratedtool") || cls.contains("gt_meta_tool")
                || cls.contains("itemgttoolbox") || cls.contains("itemtoolbox")
                || cls.contains("wrench") || cls.contains("screwdriver") || cls.contains("mallet")
                || cls.contains("crowbar") || cls.contains("soldering") || cls.contains("wirecutter")
                || cls.contains("chisel") || cls.contains("wirelessterminal") || cls.contains("wirelesscrafting")
                || cls.contains("flintandsteel") || cls.contains("lighter") || cls.contains("wand")
                || cls.contains("constructabletrigger") || cls.contains("projector") || cls.contains("spray")
                || cls.contains("defoliageaxe") || cls.contains("healingaxe")) {
            return true;
        }
        String unloc = stack.getItem().getUnlocalizedName(stack);
        if (unloc != null) {
            String l = unloc.toLowerCase();
            return l.contains("wrench") || l.contains("screwdriver") || l.contains("mallet")
                    || l.contains("crowbar") || l.contains("soldering") || l.contains("bucket")
                    || l.contains("cell") || l.contains("flintandsteel") || l.contains("chisel")
                    || l.contains("wireless") || l.contains("projector") || l.contains("wand")
                    || l.contains("ducttape") || l.contains("spray") || l.contains("toolbox");
        }
        return false;
    }
}
