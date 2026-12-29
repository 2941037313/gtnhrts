package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.world.StorageAccessConfig;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.api.Rotation;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.GtnhToolMatchLogic;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.WorldStation;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Vec3;
import net.minecraftforge.fluids.FluidStack;

import java.util.Map;

/**
 * GTNH 炼药锅洗矿（{@code gt.recipe.cauldron}）的 100% 合法生存执行步骤：
 * 走到原版炼药锅旁，使用水桶 / 装水陶桶将锅装满水（空桶会自动从旁边的铁路 Railcraft 蓄水池或无限水源打水补充），
 * 随后手持含杂粉 / 纯净粉或粉碎矿石整组右键装有水的炼药锅，触发 GT5u 的 {@code MetaGeneratedItem01.onItemUse}
 * 在手中一次性把整组矿粉清洗干净！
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
    private WaterFillAction refillBucket;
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

    public boolean needsStorageSpace() {
        return refillBucket != null && refillBucket.needsStorageSpace();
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
        if (station == null || inputKey == null) {
            failureReason = "Invalid cauldron washing stage";
            return Status.FAILED;
        }
        if (initialOutputCount < 0) {
            initialOutputCount = countOutputInInv(mc);
        }
        if (countOutputInInv(mc) - initialOutputCount >= stage.expectedOutputCount) {
            cancel(mc);
            return Status.DONE;
        }

        if (phase != Phase.REFILL_BUCKET_FROM_TANK) HeadlessContainerHelper.closeServerContainerSafely(mc);

        BlockPos3 pos = station.pos;
        if (mc.theWorld.getBlock(pos.x, pos.y, pos.z) != Blocks.cauldron) {
            cancel(mc);
            failureReason = "Cauldron missing at " + pos;
            return Status.FAILED;
        }

        switch (phase) {
            case WALK_TO_CAULDRON: {
                if (InputOverrideHandler.findReachableBlockHit(mc, pos) != null) {
                    NavigationEngine.get().cancel();
                    pathStarted = false;
                    walkTicks = 0;
                    pathAttempts = 0;
                    phase = decideNextAction(mc, pos);
                    return Status.RUNNING;
                }
                walkTicks++;
                if (walkTicks > 600) {
                    NavigationEngine.get().cancel();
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
                        NavigationEngine.get().setGoalAndPath(Goals.block(vantage));
                    } else {
                        NavigationEngine.get().setGoalAndPath(Goals.near(pos.x, pos.y, pos.z, 2));
                    }
                } else if (!NavigationEngine.get().isBusy()) {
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
                if (refillBucket == null) {
                    int emptySlot = findEmptyBucketSlot(mc);
                    if (emptySlot < 0) {
                        failureReason = "Cauldron refill needs an empty bucket";
                        return Status.FAILED;
                    }
                    ItemKey empty = ItemKeyAdapter.fromStack(mc.thePlayer.inventory.mainInventory[emptySlot]);
                    ItemKey filled = ItemKey.of("minecraft:bucket".equals(empty.registryId)
                            ? "minecraft:water_bucket" : "IguanaTweaksTConstruct:clayBucketWater");
                    failureReason = "";
                    refillBucket = new WaterFillAction(empty, filled);
                }
                Status status = refillBucket.tick(mc);
                if (status == Status.FAILED) failureReason = refillBucket.getFailureReason();
                if (status != Status.DONE) return status;
                refillBucket = null;
                phase = Phase.WALK_TO_CAULDRON;
                return Status.RUNNING;
            }

            case REFILL_CAULDRON: {
                int waterSlot = findWaterBucketSlot(mc);
                if (waterSlot < 0) {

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
        HeadlessContainerHelper.swapMainInventoryToHotbar(mc, mainInvIdx, 8);
        swapWaitTicks = 2;
        return false;
    }

    private static void sendLookPacketAndRotate(Minecraft mc, Rotation rot) {
        if (rot == null) return;
        NavigationEngine.get().input().faceInteraction(mc.thePlayer, rot);
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                    rot.yaw, rot.pitch, mc.thePlayer.onGround));
        }
    }

    private int findInputSlot(Minecraft mc) {
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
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
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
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
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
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
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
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

    @Override
    public String getStatusText() {
        if (refillBucket != null) return refillBucket.getStatusText();
        return RtsI18n.zhEn("炼药锅洗矿 -> ", "Cauldron washing -> ") + stage.recipe.primaryOutput.displayName;
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (refillBucket != null) {
            refillBucket.cancel(mc);
            refillBucket = null;
        }
        NavigationEngine.get().cancel();
    }
}
