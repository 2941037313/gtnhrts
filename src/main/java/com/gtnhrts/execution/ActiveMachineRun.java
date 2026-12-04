package com.gtnhrts.execution;

import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Live state for a machine or multiblock stage currently running asynchronously in the world
 * after the player loaded its inputs and walked away to service other stations in parallel.
 */
public final class ActiveMachineRun {
    public final ProductionPlan.PlannedStage stage;
    /** Dynamically assigned compatible world station (may be a free 2nd/3rd copy of the machine for parallel load-balancing!). */
    public final WorldStation assignedStation;
    public final Map<ItemKey, Integer> remainingItemsToLoad = new LinkedHashMap<>();
    public final Map<ItemKey, Integer> remainingFluidsToLoad = new LinkedHashMap<>();
    public final List<ItemKey> catalystsToLoad = new ArrayList<>();
    public final List<ItemKey> catalystsLoaded = new ArrayList<>();

    public int collectedOutput;
    public final long loadedAtTick;
    public long lastVisitTick;
    public boolean sawActive;
    public boolean loadedOnce;
    public int emptyCollectVisits;
    /** Bug #107: Set when a chanced-output stage finishes all loaded batches without hitting expectedOutputCount. */
    public boolean chancedShortfall;
    public int chancedLocalRetries;
    /** Optional bound ProductionLine (SINGLE_MACHINE_PROXY, BLACK_BOX, or PASSIVE) for explicit-port routing. */
    public com.gtnhrts.lines.ProductionLine boundLine;
    /** 4-tier adaptive zero-timer harvest tracker (used by BLACK_BOX and PASSIVE production lines). */
    public com.gtnhrts.lines.AdaptiveHarvestTracker harvestTracker;
    /** Baseline output port counts captured prior to feeding a BLACK_BOX/PASSIVE line. */
    public final Map<com.gtnhrts.baritone.api.BlockPos3, Integer> baselineOutputSnapshot = new LinkedHashMap<>();

    public ActiveMachineRun(ProductionPlan.PlannedStage stage, long nowTick) {
        this(stage, stage.station, nowTick);
    }

    public ActiveMachineRun(ProductionPlan.PlannedStage stage, WorldStation assignedStation, long nowTick) {
        this.stage = stage;
        this.assignedStation = assignedStation != null ? assignedStation : stage.station;
        this.loadedAtTick = nowTick;
        this.lastVisitTick = nowTick;
        for (Map.Entry<ItemKey, Integer> e : stage.consumedInputs.entrySet()) {
            if (e.getValue() <= 0) continue;
            if (e.getKey().isFluid()) {
                remainingFluidsToLoad.put(e.getKey(), e.getValue());
            } else {
                remainingItemsToLoad.put(e.getKey(), e.getValue());
            }
        }
        this.catalystsToLoad.addAll(stage.requiredTools);
    }

    public boolean isComplete() {
        return collectedOutput >= stage.expectedOutputCount;
    }

    public boolean hasRemainingInputsToLoad() {
        if (!catalystsToLoad.isEmpty()) return true;
        for (int v : remainingItemsToLoad.values()) {
            if (v > 0) return true;
        }
        for (int v : remainingFluidsToLoad.values()) {
            if (v > 0) return true;
        }
        return false;
    }

    public boolean locksTool(ItemKey tool) {
        if (tool == null) return false;
        for (ItemKey c : catalystsLoaded) {
            if (c.matches(tool) || tool.matches(c)) return true;
        }
        for (ItemKey c : catalystsToLoad) {
            if (c.matches(tool) || tool.matches(c)) return true;
        }
        return false;
    }

    public boolean isWorkingInWorld(Minecraft mc) {
        if (mc == null || mc.theWorld == null || assignedStation == null) return false;
        com.gtnhrts.baritone.api.BlockPos3 tpos = assignedStation.getTelemetryPos();
        TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
        if (assignedStation.type == com.gtnhrts.world.StationType.RAILCRAFT_COKE_OVEN && te != null) {
            return com.gtnhrts.execution.actions.MachineProcessAction.isRailcraftCokeOvenCooking(te);
        }
        if (te instanceof TileEntityFurnace) {
            if (((TileEntityFurnace) te).isBurning()) return true;
            return mc.theWorld.getBlock(tpos.x, tpos.y, tpos.z)
                    == net.minecraft.init.Blocks.lit_furnace;
        }
        return GtMachineInspector.isMachineActive(te);
    }

    public void updateActivity(Minecraft mc) {
        if (isWorkingInWorld(mc)) {
            sawActive = true;
        }
    }

    /** Estimates remaining processing ticks for furnace/machine suspend countdowns (Bug #15). */
    public long estimateRemainingTicks(long nowTick) {
        if (stage == null) return 0L;
        long totalEst = Math.max(20L, stage.estimatedDurationTicks());
        long elapsed = Math.max(0L, nowTick - loadedAtTick);
        return Math.max(0L, totalEst - elapsed);
    }

    /**
     * Returns true when this asynchronously running station should be visited to collect finished outputs
     * or top up partial inputs.
     *
     * <p>Waits until the machine completely finishes its current craft instead of interrupting mid-work
     * for partial collects, except when inputs genuinely need a top-up or a huge batch (&gt;1 stack / &gt;16kL)
     * would otherwise overflow the machine's output slot/tank.
     */
    public boolean isReadyForVisit(Minecraft mc, long nowTick) {
        if (isComplete()) return true;
        if (boundLine != null) {
            return isProductionLineReadyForVisit(mc, nowTick);
        }
        boolean active = isWorkingInWorld(mc);
        if (active) sawActive = true;
        long sinceVisit = nowTick - lastVisitTick;

        // 1. Machine was active and just finished completely -> collect immediately!
        if (sawActive && !active && sinceVisit >= 5) {
            return true;
        }
        // 2. Machine isn't active (either finished very quickly before first observation, or idle/needs check)
        if (!active) {
            int expected = stage != null ? stage.estimatedDurationTicks() : 30;
            int waitIdle = Math.max(25, Math.min(80, expected + 10));
            if (sinceVisit >= waitIdle) {
                return true;
            }
        }
        // 3. Machine still needs more inputs (multi-stack or multi-tank batch):
        //    - Solid inputs: wait until machine finishes current stack (!active) so we never interrupt mid-work!
        //    - Fluid inputs: allow refilling tank every 15s (300 ticks) if tank is smaller than total fluid needed.
        if (hasRemainingInputsToLoad()) {
            if (!active) return true;
            boolean hasFluidRem = false;
            for (int v : remainingFluidsToLoad.values()) {
                if (v > 0) { hasFluidRem = true; break; }
            }
            if (hasFluidRem && sinceVisit >= 300) {
                return true;
            }
        }
        // 4. Bug #96b: Early fluid collection once singleblock output tank already holds enough target fluid
        //    to finish this stage (e.g. poured 5000L Oil for 2004L Lubricant — don't stall waiting for surplus 992L Oil!).
        if (stage != null && stage.recipe.primaryOutput.isFluid()
                && assignedStation != null && assignedStation.type == StationType.GT_SINGLEBLOCK
                && sinceVisit >= 40) {
            int neededRem = stage.expectedOutputCount - collectedOutput;
            if (neededRem > 0) {
                int inTank = GtMachineInspector.getSingleblockOutputFluidAmount(
                        mc.theWorld, assignedStation.pos, stage.recipe.primaryOutput.getFluidName());
                if (inTank >= neededRem) {
                    return true;
                }
            }
        }
        // 4b. Bug #108: Early solid collection for over-provisioned chanced stages (<100%):
        //     the moment output slots hold >= neededRem (e.g. Gallium Dust dropped on batch #2 of 16),
        //     collect immediately instead of waiting for all remaining surplus batches!
        if (stage != null && !stage.recipe.primaryOutput.isFluid()
                && stage.recipe.outputChance < 10000
                && assignedStation != null && assignedStation.type == StationType.GT_SINGLEBLOCK
                && sinceVisit >= 40) {
            int neededRem = stage.expectedOutputCount - collectedOutput;
            if (neededRem > 0) {
                int inOut = GtMachineInspector.getSingleblockOutputItemCount(
                        mc.theWorld, assignedStation.pos, stage.recipe.primaryOutput);
                if (inOut >= neededRem) {
                    return true;
                }
            }
        }
        // 5. Overflow guard ONLY for huge fluid batches (>16kL) where output tank can overflow without pausing
        if (stage != null && stage.recipe.primaryOutput.isFluid()
                && stage.expectedOutputCount > 16000 && sinceVisit >= 600) {
            return true;
        }
        return false;
    }

    public Map<ItemKey, Integer> getRemainingTopUpDeficits() {
        Map<ItemKey, Integer> req = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : remainingItemsToLoad.entrySet()) {
            if (e.getValue() > 0) req.put(e.getKey(), e.getValue());
        }
        for (Map.Entry<ItemKey, Integer> e : remainingFluidsToLoad.entrySet()) {
            if (e.getValue() > 0) req.put(e.getKey(), e.getValue());
        }
        return req;
    }

    public String shortLabel() {
        String where = assignedStation != null ? assignedStation.displayName
                : com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.machine", "Machine");
        return "#" + (stage.stageIndex + 1) + " " + where + " (" + collectedOutput + "/" + stage.expectedOutputCount
                + " " + stage.recipe.primaryOutput.displayName + ")";
    }

    private boolean isProductionLineReadyForVisit(Minecraft mc, long nowTick) {
        long sinceVisit = nowTick - lastVisitTick;
        if (boundLine.mode == com.gtnhrts.lines.ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
            boolean active = isWorkingInWorld(mc);
            if (active) sawActive = true;
            com.gtnhrts.lines.VirtualMachineShadow sh =
                    com.gtnhrts.lines.VirtualMachineShadowManager.get().getByLineId(boundLine.id);
            int neededRem = Math.max(1, stage.expectedOutputCount - collectedOutput);
            // Early harvest the exact tick our Digital Twin predicts enough finished output in the output port!
            if (sh != null && sh.getPredictedOutputCount(stage.recipe.primaryOutput) >= neededRem && sinceVisit >= 15) {
                return true;
            }
            if (sawActive && !active && sinceVisit >= 10) {
                return true;
            }
            if (!active && sinceVisit >= 45) {
                return true;
            }
            if (hasRemainingInputsToLoad() && !active && sinceVisit >= 20) {
                return true;
            }
            return false;
        }

        // BLACK_BOX & PASSIVE: driven by 4-tier zero-manual-timer AdaptiveHarvestTracker!
        if (harvestTracker == null) {
            return sinceVisit >= 40;
        }
        if (!harvestTracker.tickAndShouldProbe()) {
            return false;
        }
        // Tier 1 (Client-Synced Storage Drawer / Barrel / GT Super Chest): 0 chest opens until exact delta > 0!
        if (harvestTracker.getTier() == com.gtnhrts.lines.AdaptiveHarvestTracker.Tier.CLIENT_SYNCED_DIRECT
                && mc != null && mc.theWorld != null) {
            boolean anyDelta = false;
            for (com.gtnhrts.lines.ProductionLine.PortBinding pb : boundLine.findOutputPortsFor(stage.recipe.primaryOutput)) {
                if (pb.isAe2()) continue;
                TileEntity te = mc.theWorld.getTileEntity(pb.pos.x, pb.pos.y, pb.pos.z);
                if (te != null && com.gtnhrts.compat.StorageDrawerBridge.isClientSyncedStorage(te)) {
                    Map<ItemKey, Integer> live = com.gtnhrts.compat.StorageDrawerBridge.readContents(te);
                    int cur = 0;
                    if (live != null) {
                        for (Map.Entry<ItemKey, Integer> e : live.entrySet()) {
                            if (e.getKey() != null && e.getKey().matches(stage.recipe.primaryOutput)) {
                                cur += Math.max(0, e.getValue());
                            }
                        }
                    }
                    int base = baselineOutputSnapshot.getOrDefault(pb.pos, 0);
                    if (boundLine.mode == com.gtnhrts.lines.ProductionLine.Mode.PASSIVE ? (cur > 0) : (cur > base)) {
                        anyDelta = true;
                        break;
                    }
                }
            }
            if (!anyDelta) {
                harvestTracker.recordEmptyProbe();
                return false;
            }
        }
        return true;
    }

    public boolean isMultiblock() {
        return assignedStation != null && assignedStation.type == StationType.GT_MULTIBLOCK;
    }

    public boolean isProductionLineRun() {
        return boundLine != null;
    }
}
