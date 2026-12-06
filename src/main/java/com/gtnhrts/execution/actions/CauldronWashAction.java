package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.api.Rotation;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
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
    private int walkTicks;
    private int pathAttempts;
    private int ticksInPhase;
    private int settleTicks;
    private int swapWaitTicks;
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
            BaritoneEngine.get().cancel();
            return Status.DONE;
        }

        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);

        BlockPos3 pos = station.pos;
        if (mc.theWorld.getBlock(pos.x, pos.y, pos.z) != Blocks.cauldron) {
            failureReason = "Cauldron missing at " + pos;
            return Status.FAILED;
        }

        switch (phase) {
            case WALK_TO_CAULDRON: {
                if (InputOverrideHandler.findReachableBlockHit(mc, pos) != null) {
                    BaritoneEngine.get().cancel();
                    pathStarted = false;
                    walkTicks = 0;
                    pathAttempts = 0;
                    phase = decideNextAction(mc, pos);
                    return Status.RUNNING;
                }
                walkTicks++;
                if (walkTicks > 600) {
                    BaritoneEngine.get().cancel();
                    failureReason = "Timed out walking to Cauldron at " + pos;
                    return Status.FAILED;
                }
                if (!pathStarted) {
                    if (pathAttempts >= 5) {
                        failureReason = "Cannot reach Cauldron at " + pos;
                        return Status.FAILED;
                    }
                    pathStarted = true;
                    boolean retry = pathAttempts > 0;
                    pathAttempts++;
                    BlockPos3 vantage = InputOverrideHandler.findBestLineOfSightStandPos(mc, pos, retry);
                    if (vantage != null) {
                        BaritoneEngine.get().setGoalAndPath(Goals.block(vantage));
                    } else {
                        BaritoneEngine.get().setGoalAndPath(Goals.near(pos.x, pos.y, pos.z, 2));
                    }
                } else if (!BaritoneEngine.get().isBusy()) {
                    pathStarted = false;
                    if (InputOverrideHandler.findReachableBlockHit(mc, pos) != null) {
                        walkTicks = 0;
                        pathAttempts = 0;
                        phase = decideNextAction(mc, pos);
                        return Status.RUNNING;
                    }
                    if (pathAttempts >= 5) {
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
                Block wb = mc.theWorld.getBlock(waterSourcePos.x, waterSourcePos.y, waterSourcePos.z);
                boolean isWaterLiquid = (wb == Blocks.water || wb == Blocks.flowing_water);
                InputOverrideHandler.AimHit waterHit = InputOverrideHandler.findReachableBlockHit(
                        mc, waterSourcePos, isWaterLiquid);
                if (waterHit == null) {
                    walkTicks++;
                    if (walkTicks > 600) {
                        BaritoneEngine.get().cancel();
                        failureReason = "Timed out walking to Water Source at " + waterSourcePos;
                        return Status.FAILED;
                    }
                    if (!pathStarted) {
                        if (pathAttempts >= 5) {
                            failureReason = "Cannot reach Water Source at " + waterSourcePos;
                            return Status.FAILED;
                        }
                        pathStarted = true;
                        boolean retry = pathAttempts > 0;
                        pathAttempts++;
                        BlockPos3 vantage = isWaterLiquid
                                ? findLiquidStandVantage(mc, waterSourcePos)
                                : InputOverrideHandler.findBestLineOfSightStandPos(mc, waterSourcePos, retry);
                        if (vantage != null) {
                            BaritoneEngine.get().setGoalAndPath(Goals.block(vantage));
                        } else {
                            BaritoneEngine.get().setGoalAndPath(Goals.near(waterSourcePos.x, waterSourcePos.y, waterSourcePos.z, 2));
                        }
                    } else if (!BaritoneEngine.get().isBusy()) {
                        pathStarted = false;
                        if (pathAttempts >= 5
                                && InputOverrideHandler.findReachableBlockHit(mc, waterSourcePos, isWaterLiquid) == null) {
                            failureReason = "Cannot reach Water Source at " + waterSourcePos;
                            return Status.FAILED;
                        }
                    }
                    return Status.RUNNING;
                }
                if (pathStarted) {
                    BaritoneEngine.get().cancel();
                    pathStarted = false;
                }
                walkTicks = 0;
                pathAttempts = 0;

                if (swapWaitTicks > 0) {
                    swapWaitTicks--;
                    return Status.RUNNING;
                }
                if (!ensureInHotbarAndSelect(mc, emptySlot)) {
                    return Status.RUNNING;
                }
                ItemStack held = mc.thePlayer.inventory.getCurrentItem();
                if (held == null) {
                    return Status.RUNNING;
                }
                Rotation rot = waterHit.rotation;
                sendLookPacketAndRotate(mc, rot);
                if (isWaterLiquid) {
                    mc.playerController.sendUseItem(mc.thePlayer, mc.theWorld, held);
                } else {
                    Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
                    double dx = eye.xCoord - (waterSourcePos.x + 0.5);
                    double dz = eye.zCoord - (waterSourcePos.z + 0.5);
                    int horizSide = Math.abs(dx) >= Math.abs(dz) ? (dx >= 0 ? 5 : 4) : (dz >= 0 ? 3 : 2);
                    int side = (waterHit.hit != null && waterHit.hit.sideHit >= 2) ? waterHit.hit.sideHit : horizSide;
                    Vec3 hitVec = (waterHit.hit != null && waterHit.hit.sideHit >= 2)
                            ? waterHit.hit.hitVec
                            : Vec3.createVectorHelper(waterSourcePos.x + 0.5, waterSourcePos.y + 0.5, waterSourcePos.z + 0.5);
                    mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                            waterSourcePos.x, waterSourcePos.y, waterSourcePos.z, side, hitVec);
                }
                settleTicks = 4;
                phase = Phase.SETTLE;
                return Status.RUNNING;
            }

            case REFILL_CAULDRON: {
                int waterSlot = findWaterBucketSlot(mc);
                if (waterSlot < 0) {
                    waterSourcePos = findNearbyWaterRefillBlock(mc, pos);
                    pathStarted = false;
                    walkTicks = 0;
                    pathAttempts = 0;
                    phase = Phase.REFILL_BUCKET_FROM_TANK;
                    return Status.RUNNING;
                }
                InputOverrideHandler.AimHit caulHit = InputOverrideHandler.findReachableBlockHit(mc, pos);
                if (caulHit == null) {
                    pathStarted = false;
                    walkTicks = 0;
                    pathAttempts = 0;
                    phase = Phase.WALK_TO_CAULDRON;
                    return Status.RUNNING;
                }
                if (swapWaitTicks > 0) {
                    swapWaitTicks--;
                    return Status.RUNNING;
                }
                if (!ensureInHotbarAndSelect(mc, waterSlot)) {
                    return Status.RUNNING;
                }
                ItemStack held = mc.thePlayer.inventory.getCurrentItem();
                if (held == null) {
                    return Status.RUNNING;
                }
                sendLookPacketAndRotate(mc, caulHit.rotation);
                GtnhRtsMod.LOG.info("[CauldronWash] Refilling empty Cauldron@{} with {}",
                        pos, held.getDisplayName());
                int side = caulHit.hit != null ? caulHit.hit.sideHit : 1;
                Vec3 hv = (caulHit.hit != null && caulHit.hit.hitVec != null)
                        ? caulHit.hit.hitVec
                        : Vec3.createVectorHelper(pos.x + 0.5, pos.y + 0.9, pos.z + 0.5);
                mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                        pos.x, pos.y, pos.z, side, hv);
                settleTicks = 4;
                phase = Phase.SETTLE;
                return Status.RUNNING;
            }

            case WASH_STACK: {
                int waterLvl = mc.theWorld.getBlockMetadata(pos.x, pos.y, pos.z);
                if (waterLvl <= 0) {
                    phase = Phase.REFILL_CAULDRON;
                    return Status.RUNNING;
                }
                InputOverrideHandler.AimHit caulHit = InputOverrideHandler.findReachableBlockHit(mc, pos);
                if (caulHit == null) {
                    pathStarted = false;
                    walkTicks = 0;
                    pathAttempts = 0;
                    phase = Phase.WALK_TO_CAULDRON;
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
                if (swapWaitTicks > 0) {
                    swapWaitTicks--;
                    return Status.RUNNING;
                }
                if (!ensureInHotbarAndSelect(mc, inSlot)) {
                    return Status.RUNNING;
                }
                ItemStack held = mc.thePlayer.inventory.getCurrentItem();
                if (held == null || !ItemKeyAdapter.stackMatches(held, inputKey)) {
                    return Status.RUNNING;
                }
                sendLookPacketAndRotate(mc, caulHit.rotation);
                GtnhRtsMod.LOG.info("[CauldronWash] Washing {}x {} in Cauldron@{} (waterLvl={})",
                        held.stackSize, held.getDisplayName(), pos, waterLvl);
                int side = caulHit.hit != null ? caulHit.hit.sideHit : 1;
                Vec3 hv = (caulHit.hit != null && caulHit.hit.hitVec != null)
                        ? caulHit.hit.hitVec
                        : Vec3.createVectorHelper(pos.x + 0.5, pos.y + 0.9, pos.z + 0.5);
                mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                        pos.x, pos.y, pos.z, side, hv);
                settleTicks = 4;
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
            pathStarted = false;
            walkTicks = 0;
            pathAttempts = 0;
            return Phase.REFILL_BUCKET_FROM_TANK;
        }
        return Phase.WASH_STACK;
    }

    private boolean ensureInHotbarAndSelect(Minecraft mc, int mainInvIdx) {
        if (mainInvIdx < 0) return false;
        if (mainInvIdx < 9) {
            if (mc.thePlayer.inventory.currentItem != mainInvIdx) {
                mc.thePlayer.inventory.currentItem = mainInvIdx;
                mc.playerController.updateController();
                swapWaitTicks = 1;
                return false;
            }
            mc.playerController.updateController();
            return true;
        }
        com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, mainInvIdx, 8);
        swapWaitTicks = 2;
        return false;
    }

    private static void sendLookPacketAndRotate(Minecraft mc, Rotation rot) {
        if (rot == null) return;
        mc.thePlayer.rotationYaw = rot.yaw;
        mc.thePlayer.rotationPitch = rot.pitch;
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                    rot.yaw, rot.pitch, mc.thePlayer.onGround));
        }
    }

    private static BlockPos3 findLiquidStandVantage(Minecraft mc, BlockPos3 waterPos) {
        if (mc == null || mc.theWorld == null || waterPos == null) return null;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        BlockPos3 best = null;
        double bestDist = Double.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                if (dx == 0 && dz == 0) continue;
                for (int dy = 0; dy <= 2; dy++) {
                    int sx = waterPos.x + dx;
                    int sy = waterPos.y + dy;
                    int sz = waterPos.z + dz;
                    Block below = mc.theWorld.getBlock(sx, sy - 1, sz);
                    Block b0 = mc.theWorld.getBlock(sx, sy, sz);
                    Block b1 = mc.theWorld.getBlock(sx, sy + 1, sz);
                    if (below == null || !below.getMaterial().blocksMovement()) continue;
                    if (b0 != null && b0.getMaterial().blocksMovement()) continue;
                    if (b1 != null && b1.getMaterial().blocksMovement()) continue;
                    if (b0 == Blocks.water || b0 == Blocks.flowing_water) continue;
                    Vec3 eye = Vec3.createVectorHelper(sx + 0.5, sy + 1.62, sz + 0.5);
                    if (InputOverrideHandler.findReachableBlockHitFrom(mc.theWorld, eye, waterPos, 4.2D, true) != null) {
                        BlockPos3 cand = new BlockPos3(sx, sy, sz);
                        double d = feet != null ? cand.distSq(feet) : (dx * dx + dz * dz);
                        if (d < bestDist) {
                            bestDist = d;
                            best = cand;
                        }
                    }
                }
            }
        }
        return best;
    }

    private int findInputSlot(Minecraft mc) {
        int scanLen = com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, inputKey)) {
                return i;
            }
        }
        return -1;
    }

    private int countOutputInInv(Minecraft mc) {
        int sum = 0;
        int scanLen = com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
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
        int scanLen = com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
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
        int scanLen = com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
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
        return RtsI18n.zhEn("炼药锅洗矿 -> ", "Cauldron washing -> ") + stage.recipe.primaryOutput.displayName;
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
