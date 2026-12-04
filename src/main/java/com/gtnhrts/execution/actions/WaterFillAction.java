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
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Vec3;

import java.util.Map;

/**
 * 100% legit Survival execution step for refilling empty buckets / clay buckets / fluid cells
 * from a Railcraft Water Tank, BartWorks Water Pump, or vanilla Water source block
 * ({@link com.gtnhrts.recipe.RecipeStep.Kind#WATER_FILL}).
 */
public final class WaterFillAction implements IExecutionStep {
    private enum Phase {
        WALK_TO_WATER,
        FILL_CONTAINER,
        AIM_SYNC,
        SETTLE
    }

    private final ProductionPlan.PlannedStage stage;
    private final WorldStation station;
    private final ItemKey inputKey;
    private final ItemKey outputKey;

    private Phase phase = Phase.WALK_TO_WATER;
    private boolean pathStarted;
    private int ticksInPhase;
    private int settleTicks;
    private int aimSyncTicks;
    private int swapWaitTicks;
    private int initialOutputCount = -1;
    private int attempts;
    private Rotation pendingAimRot;
    private InputOverrideHandler.AimHit pendingAimHit;
    private boolean pendingIsLiquid;
    private String failureReason = "";

    public WaterFillAction(ProductionPlan.PlannedStage stage) {
        this.stage = stage;
        this.station = stage.station;
        this.outputKey = stage.recipe.primaryOutput;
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
        if (station == null || inputKey == null || outputKey == null) {
            failureReason = "Invalid water-fill stage";
            return Status.FAILED;
        }
        if (initialOutputCount < 0) {
            initialOutputCount = countInInv(mc, outputKey);
        }
        int produced = countInInv(mc, outputKey) - initialOutputCount;
        if (produced >= stage.expectedOutputCount) {
            GtnhRtsMod.LOG.info("[WaterFill] Filled {}x {} cleanly from @{}",
                    produced, outputKey.displayName, station.pos);
            return Status.DONE;
        }

        BlockPos3 pos = station.pos;
        Block targetBlock = mc.theWorld.getBlock(pos.x, pos.y, pos.z);
        boolean targetIsLiquid = (targetBlock == Blocks.water || targetBlock == Blocks.flowing_water);
        switch (phase) {
            case WALK_TO_WATER: {
                InputOverrideHandler.AimHit directAim = InputOverrideHandler.findReachableBlockHit(mc, pos, targetIsLiquid);
                if (directAim != null) {
                    BaritoneEngine.get().cancel();
                    pathStarted = false;
                    ticksInPhase = 0;
                    phase = Phase.FILL_CONTAINER;
                    return Status.RUNNING;
                }
                if (!pathStarted) {
                    pathStarted = true;
                    BlockPos3 vantage = targetIsLiquid
                            ? findWaterStandVantage(mc, pos)
                            : InputOverrideHandler.findBestLineOfSightStandPos(mc, pos, ticksInPhase > 0);
                    if (vantage != null) {
                        BaritoneEngine.get().setGoalAndPath(Goals.block(vantage));
                    } else {
                        BaritoneEngine.get().setGoalAndPath(Goals.near(pos.x, pos.y, pos.z, 2));
                    }
                } else if (!BaritoneEngine.get().isBusy()) {
                    if (InputOverrideHandler.findReachableBlockHit(mc, pos, targetIsLiquid) != null
                            || mc.thePlayer.getDistanceSq(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) <= 20.25) {
                        pathStarted = false;
                        ticksInPhase = 0;
                        phase = Phase.FILL_CONTAINER;
                        return Status.RUNNING;
                    }
                    pathStarted = false;
                    ticksInPhase++;
                    if (ticksInPhase > 4) {
                        failureReason = "Cannot reach Water Source at " + pos;
                        return Status.FAILED;
                    }
                }
                return Status.RUNNING;
            }

            case FILL_CONTAINER: {
                if (mc.thePlayer.openContainer != null && mc.thePlayer.openContainer.windowId != 0) {
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.RUNNING;
                }
                if (mc.currentScreen != null
                        && !com.gtnhrts.execution.HeadlessContainerHelper.isHeadlessHostScreen(mc)) {
                    mc.thePlayer.closeScreen();
                    return Status.RUNNING;
                }
                if (swapWaitTicks > 0) {
                    swapWaitTicks--;
                    return Status.RUNNING;
                }
                int slot = findInputSlot(mc);
                if (slot < 0) {
                    failureReason = "Missing empty container " + inputKey.displayName + " in inventory";
                    return Status.FAILED;
                }
                if (slot >= 9) {
                    int targetHotbar = 8;
                    com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, targetHotbar);
                    swapWaitTicks = 3;
                    return Status.RUNNING;
                }
                mc.thePlayer.inventory.currentItem = slot;
                ItemStack held = mc.thePlayer.inventory.getCurrentItem();
                if (held == null || !ItemKeyAdapter.stackMatches(held, inputKey)) {
                    swapWaitTicks = 2;
                    return Status.RUNNING;
                }

                if (targetIsLiquid && mc.theWorld.getBlockMetadata(pos.x, pos.y, pos.z) != 0) {
                    // Bug #7: If this exact water block briefly turned flowing, look for a nearby still source block
                    BlockPos3 nearbyStill = findNearbyStillWater(mc, pos);
                    if (nearbyStill != null) {
                        pos = nearbyStill;
                    } else {
                        failureReason = "Water block at " + pos + " is flowing (not a source block)";
                        return Status.FAILED;
                    }
                }
                Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, pos, targetIsLiquid);
                Rotation rot = aim != null
                        ? aim.rotation
                        : Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                                pos.x + 0.5, pos.y + (targetIsLiquid ? 0.85 : 0.5), pos.z + 0.5);
                mc.thePlayer.rotationYaw = rot.yaw;
                mc.thePlayer.rotationPitch = rot.pitch;
                pendingAimRot = rot;
                pendingAimHit = aim;
                pendingIsLiquid = targetIsLiquid;
                aimSyncTicks = 2;
                phase = Phase.AIM_SYNC;
                return Status.RUNNING;
            }

            case AIM_SYNC: {
                if (pendingAimRot != null) {
                    mc.thePlayer.rotationYaw = pendingAimRot.yaw;
                    mc.thePlayer.rotationPitch = pendingAimRot.pitch;
                }
                if (aimSyncTicks > 0) {
                    aimSyncTicks--;
                    return Status.RUNNING;
                }
                ItemStack held = mc.thePlayer.inventory.getCurrentItem();
                if (held == null || !ItemKeyAdapter.stackMatches(held, inputKey)) {
                    phase = Phase.FILL_CONTAINER;
                    return Status.RUNNING;
                }
                Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
                if (pendingIsLiquid) {
                    mc.playerController.sendUseItem(mc.thePlayer, mc.theWorld, held);
                } else {
                    // Railcraft TileTankWater.canDrain(UP) returns false -> always prefer a horizontal side face!
                    int side = (pendingAimHit != null && pendingAimHit.hit.sideHit >= 2)
                            ? pendingAimHit.hit.sideHit : chooseHorizontalSide(pos, eye);
                    Vec3 hitVec = (pendingAimHit != null && pendingAimHit.hit.sideHit >= 2)
                            ? pendingAimHit.hit.hitVec
                            : Vec3.createVectorHelper(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5);
                    if (attempts == 0) {
                        GtnhRtsMod.LOG.info("[WaterFill] Right-clicking {} @{} side={} with {}x {}",
                                targetBlock != null ? targetBlock.getUnlocalizedName() : "?",
                                pos, side, held.stackSize, held.getDisplayName());
                    }
                    mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                            pos.x, pos.y, pos.z, side, hitVec);
                }
                attempts++;
                settleTicks = 6;
                phase = Phase.SETTLE;
                return Status.RUNNING;
            }

            case SETTLE: {
                if (settleTicks > 0) {
                    settleTicks--;
                    return Status.RUNNING;
                }
                int nowProduced = countInInv(mc, outputKey) - initialOutputCount;
                if (nowProduced >= stage.expectedOutputCount) {
                    GtnhRtsMod.LOG.info("[WaterFill] Filled {}x {} cleanly from @{}",
                            nowProduced, outputKey.displayName, pos);
                    return Status.DONE;
                }
                if (attempts > stage.expectedOutputCount * 3 + 12) {
                    failureReason = "Water source at " + pos + " did not fill " + inputKey.displayName
                            + " (got " + nowProduced + "/" + stage.expectedOutputCount + ")";
                    return Status.FAILED;
                }
                phase = Phase.FILL_CONTAINER;
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private static BlockPos3 findWaterStandVantage(Minecraft mc, BlockPos3 waterPos) {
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

    private static BlockPos3 findNearbyStillWater(Minecraft mc, BlockPos3 center) {
        if (mc == null || mc.theWorld == null || center == null) return null;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int x = center.x + dx;
                int y = center.y;
                int z = center.z + dz;
                if (mc.theWorld.getBlock(x, y, z) == Blocks.water && mc.theWorld.getBlockMetadata(x, y, z) == 0) {
                    return new BlockPos3(x, y, z);
                }
            }
        }
        return null;
    }

    private static int chooseHorizontalSide(BlockPos3 pos, Vec3 eye) {
        double dx = eye.xCoord - (pos.x + 0.5);
        double dz = eye.zCoord - (pos.z + 0.5);
        if (Math.abs(dx) >= Math.abs(dz)) {
            return dx >= 0 ? 5 : 4; // EAST : WEST
        }
        return dz >= 0 ? 3 : 2; // SOUTH : NORTH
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

    private static int countInInv(Minecraft mc, ItemKey key) {
        if (mc == null || mc.thePlayer == null || key == null) return 0;
        int sum = 0;
        if (key.isFluid()) {
            String wantFluid = key.getFluidName();
            for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
                if (st == null || st.stackSize <= 0) continue;
                net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
                if (fs != null && fs.getFluid() != null && fs.amount > 0
                        && fs.getFluid().getName().equalsIgnoreCase(wantFluid)) {
                    sum += fs.amount * st.stackSize;
                }
            }
            return sum;
        }
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, key)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    @Override
    public void cancel(Minecraft mc) {
        BaritoneEngine.get().cancel();
    }

    @Override
    public String getStatusText() {
        return "集水装填 -> " + (outputKey != null ? outputKey.displayName : "?");
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }
}
