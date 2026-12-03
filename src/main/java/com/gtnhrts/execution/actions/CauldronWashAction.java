package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.api.Rotation;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Vec3;
import net.minecraftforge.fluids.FluidStack;

import java.util.Map;

/**
 * 100% legit Survival execution step for GTNH Cauldron Washing ({@code gt.recipe.cauldron}):
 * walks adjacent to a Vanilla Cauldron, refills it from a Water Bucket / Clay Water Bucket
 * (auto-refilling empty buckets from an adjacent Railcraft Water Tank or water source block),
 * then right-clicks the water-filled Cauldron while holding the Impure/Pure Dust or Crushed Ore stack
 * so GT5u's {@code MetaGeneratedItem01.onItemUse} washes the entire stack cleanly in-hand!
 */
public final class CauldronWashAction implements IExecutionStep {
    private enum Phase {
        WALK_TO_CAULDRON,
        REFILL_BUCKET_FROM_TANK,
        REFILL_CAULDRON,
        WASH_STACK,
        SETTLE
    }

    private final ProductionPlan.PlannedStage stage;
    private final WorldStation station;
    private final ItemKey inputKey;
    private Phase phase = Phase.WALK_TO_CAULDRON;
    private boolean pathStarted;
    private int ticksInPhase;
    private int settleTicks;
    private int waterAimSyncTicks;
    private int initialOutputCount = -1;
    private BlockPos3 waterSourcePos;
    private String failureReason = "";

    public CauldronWashAction(ProductionPlan.PlannedStage stage) {
        this.stage = stage;
        this.station = stage.station;
        ItemKey foundIn = null;
        for (Map.Entry<ItemKey, Integer> e : stage.consumedInputs.entrySet()) {
            if (e.getValue() > 0 && !e.getKey().isFluid()) {
                foundIn = e.getKey();
                break;
            }
        }
        this.inputKey = foundIn;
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
        if (station == null || inputKey == null) {
            failureReason = "Invalid cauldron washing stage";
            return Status.FAILED;
        }
        if (initialOutputCount < 0) {
            initialOutputCount = countOutputInInv(mc);
        }
        if (countOutputInInv(mc) - initialOutputCount >= stage.expectedOutputCount) {
            return Status.DONE;
        }

        BlockPos3 pos = station.pos;
        if (mc.theWorld.getBlock(pos.x, pos.y, pos.z) != Blocks.cauldron) {
            failureReason = "Cauldron missing at " + pos;
            return Status.FAILED;
        }

        switch (phase) {
            case WALK_TO_CAULDRON: {
                double distSq = mc.thePlayer.getDistanceSq(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5);
                if (distSq <= 12.0) {
                    BaritoneEngine.get().cancel();
                    pathStarted = false;
                    ticksInPhase = 0;
                    phase = decideNextAction(mc, pos);
                    return Status.RUNNING;
                }
                if (!pathStarted) {
                    pathStarted = true;
                    BaritoneEngine.get().setGoalAndPath(Goals.near(pos.x, pos.y, pos.z, 2));
                } else if (!BaritoneEngine.get().isBusy()) {
                    pathStarted = false;
                    ticksInPhase++;
                    if (ticksInPhase > 40) {
                        failureReason = "Cannot reach Cauldron at " + pos;
                        return Status.FAILED;
                    }
                }
                return Status.RUNNING;
            }

            case REFILL_BUCKET_FROM_TANK: {
                if (waterSourcePos == null) {
                    failureReason = "Cauldron at " + pos + " is empty and no Water Bucket or nearby Water Tank/Water found";
                    return Status.FAILED;
                }
                int emptySlot = findEmptyBucketSlot(mc);
                if (emptySlot < 0) {
                    failureReason = "Cauldron at " + pos + " is empty (need a Water Bucket or Clay Water Bucket)";
                    return Status.FAILED;
                }
                if (!ensureInHotbarAndSelect(mc, emptySlot)) {
                    return Status.RUNNING;
                }
                lookAtBlock(mc, waterSourcePos);
                if (waterAimSyncTicks < 2) {
                    waterAimSyncTicks++;
                    return Status.RUNNING;
                }
                waterAimSyncTicks = 0;
                ItemStack held = mc.thePlayer.inventory.getCurrentItem();
                Block wb = mc.theWorld.getBlock(waterSourcePos.x, waterSourcePos.y, waterSourcePos.z);
                if (wb == Blocks.water || wb == Blocks.flowing_water) {
                    mc.playerController.sendUseItem(mc.thePlayer, mc.theWorld, held);
                } else {
                    Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
                    double dx = eye.xCoord - (waterSourcePos.x + 0.5);
                    double dz = eye.zCoord - (waterSourcePos.z + 0.5);
                    int side = Math.abs(dx) >= Math.abs(dz) ? (dx >= 0 ? 5 : 4) : (dz >= 0 ? 3 : 2);
                    mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                            waterSourcePos.x, waterSourcePos.y, waterSourcePos.z, side,
                            Vec3.createVectorHelper(waterSourcePos.x + 0.5, waterSourcePos.y + 0.5, waterSourcePos.z + 0.5));
                }
                settleTicks = 6;
                phase = Phase.SETTLE;
                return Status.RUNNING;
            }

            case REFILL_CAULDRON: {
                int waterSlot = findWaterBucketSlot(mc);
                if (waterSlot < 0) {
                    waterSourcePos = findNearbyWaterRefillBlock(mc, pos);
                    phase = Phase.REFILL_BUCKET_FROM_TANK;
                    return Status.RUNNING;
                }
                if (!ensureInHotbarAndSelect(mc, waterSlot)) {
                    return Status.RUNNING;
                }
                lookAtBlock(mc, pos);
                ItemStack held = mc.thePlayer.inventory.getCurrentItem();
                GtnhRtsMod.LOG.info("[CauldronWash] Refilling empty Cauldron@{} with {}",
                        pos, held != null ? held.getDisplayName() : "?");
                mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                        pos.x, pos.y, pos.z, 1,
                        Vec3.createVectorHelper(pos.x + 0.5, pos.y + 0.9, pos.z + 0.5));
                settleTicks = 6;
                phase = Phase.SETTLE;
                return Status.RUNNING;
            }

            case WASH_STACK: {
                int waterLvl = mc.theWorld.getBlockMetadata(pos.x, pos.y, pos.z);
                if (waterLvl <= 0) {
                    phase = Phase.REFILL_CAULDRON;
                    return Status.RUNNING;
                }
                int inSlot = findInputSlot(mc);
                if (inSlot < 0) {
                    if (countOutputInInv(mc) - initialOutputCount >= stage.expectedOutputCount) {
                        return Status.DONE;
                    }
                    failureReason = "Missing cauldron wash input in inventory: " + inputKey.displayName;
                    return Status.FAILED;
                }
                if (!ensureInHotbarAndSelect(mc, inSlot)) {
                    return Status.RUNNING;
                }
                lookAtBlock(mc, pos);
                ItemStack held = mc.thePlayer.inventory.getCurrentItem();
                if (held == null || !ItemKeyAdapter.stackMatches(held, inputKey)) {
                    return Status.RUNNING;
                }
                GtnhRtsMod.LOG.info("[CauldronWash] Washing {}x {} in Cauldron@{} (waterLvl={})",
                        held.stackSize, held.getDisplayName(), pos, waterLvl);
                mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                        pos.x, pos.y, pos.z, 1,
                        Vec3.createVectorHelper(pos.x + 0.5, pos.y + 0.9, pos.z + 0.5));
                settleTicks = 6;
                phase = Phase.SETTLE;
                return Status.RUNNING;
            }

            case SETTLE: {
                if (settleTicks > 0) {
                    settleTicks--;
                    return Status.RUNNING;
                }
                if (countOutputInInv(mc) - initialOutputCount >= stage.expectedOutputCount) {
                    GtnhRtsMod.LOG.info("[CauldronWash] Completed washing {}x {}",
                            countOutputInInv(mc) - initialOutputCount, stage.recipe.primaryOutput.displayName);
                    return Status.DONE;
                }
                ticksInPhase++;
                if (ticksInPhase > 30) {
                    failureReason = "Cauldron washing made no progress for " + inputKey.displayName;
                    return Status.FAILED;
                }
                phase = decideNextAction(mc, pos);
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private Phase decideNextAction(Minecraft mc, BlockPos3 pos) {
        int waterLvl = mc.theWorld.getBlockMetadata(pos.x, pos.y, pos.z);
        if (waterLvl <= 0) {
            if (findWaterBucketSlot(mc) >= 0) {
                return Phase.REFILL_CAULDRON;
            }
            waterSourcePos = findNearbyWaterRefillBlock(mc, pos);
            return Phase.REFILL_BUCKET_FROM_TANK;
        }
        return Phase.WASH_STACK;
    }

    private boolean ensureInHotbarAndSelect(Minecraft mc, int mainInvIdx) {
        if (mainInvIdx < 0) return false;
        if (mainInvIdx < 9) {
            mc.thePlayer.inventory.currentItem = mainInvIdx;
            return true;
        }
        // Bug #55: Resolve actual ContainerPlayer slotNumber via HeadlessContainerHelper
        com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, mainInvIdx, 8);
        return false; // Wait 1 tick for swap sync
    }

    private static void lookAtBlock(Minecraft mc, BlockPos3 target) {
        Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
        Rotation rot = Rotation.lookAt(
                eye.xCoord, eye.yCoord, eye.zCoord,
                target.x + 0.5, target.y + 0.5, target.z + 0.5);
        mc.thePlayer.rotationYaw = rot.yaw;
        mc.thePlayer.rotationPitch = rot.pitch;
    }

    private int findInputSlot(Minecraft mc) {
        for (int i = 0; i < mc.thePlayer.inventory.mainInventory.length; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, inputKey)) {
                return i;
            }
        }
        return -1;
    }

    private int countOutputInInv(Minecraft mc) {
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, stage.recipe.primaryOutput)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    public static boolean hasAnyBucketInInv(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return false;
        return findWaterBucketSlot(mc) >= 0 || findEmptyBucketSlot(mc) >= 0;
    }

    private static int findWaterBucketSlot(Minecraft mc) {
        for (int i = 0; i < mc.thePlayer.inventory.mainInventory.length; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || st.getItem() == null) continue;
            String reg = String.valueOf(GameData.getItemRegistry().getNameForObject(st.getItem())).toLowerCase();
            if (reg.equals("minecraft:water_bucket") || reg.contains("claybucketwater")) {
                return i;
            }
            FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs != null && fs.getFluid() != null && "water".equalsIgnoreCase(fs.getFluid().getName())
                    && fs.amount >= 1000 && reg.contains("bucket")) {
                return i;
            }
        }
        return -1;
    }

    private static int findEmptyBucketSlot(Minecraft mc) {
        for (int i = 0; i < mc.thePlayer.inventory.mainInventory.length; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || st.getItem() == null) continue;
            String reg = String.valueOf(GameData.getItemRegistry().getNameForObject(st.getItem())).toLowerCase();
            if (reg.equals("minecraft:bucket") || reg.contains("claybucketfired")) {
                return i;
            }
        }
        return -1;
    }

    private static BlockPos3 findNearbyWaterRefillBlock(Minecraft mc, BlockPos3 center) {
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -1; dy <= 2; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    int x = center.x + dx, y = center.y + dy, z = center.z + dz;
                    Block b = mc.theWorld.getBlock(x, y, z);
                    if (b == Blocks.water && mc.theWorld.getBlockMetadata(x, y, z) == 0) {
                        return new BlockPos3(x, y, z);
                    }
                    String reg = String.valueOf(GameData.getBlockRegistry().getNameForObject(b));
                    if ("Railcraft:machine.alpha".equals(reg) && mc.theWorld.getBlockMetadata(x, y, z) == 14) {
                        return new BlockPos3(x, y, z);
                    }
                }
            }
        }
        return null;
    }

    @Override
    public String getStatusText() {
        return "炼药锅洗矿 -> " + stage.recipe.primaryOutput.displayName;
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        BaritoneEngine.get().cancel();
    }
}
