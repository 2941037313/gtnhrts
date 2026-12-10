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
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Vec3;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 从铁路（Railcraft）蓄水池、BartWorks 水泵或原版无限水源合法打水装满空铁桶 / 空陶桶 / 空流体单元的执行步骤
 * （对应 {@link com.gtnhrts.recipe.RecipeStep.Kind#WATER_FILL}）。
 */
public final class WaterFillAction implements IExecutionStep {

    /**
     * 可无头测试的纯 Java 原地连续打水节拍控制策略。
     * 每次点击强制执行至少 {@value #MIN_COOLDOWN_TICKS} tick 的最短冷却，随后逐 tick 轮询实时背包数量
     * （上限 {@value #MAX_SETTLE_TICKS} tick），使原地批量灌装多枚水单元达到 2-3 tick/个的高速节拍，
     * 告别呆板的固定 11 tick/个等待！
     */
    public static final class PacingPolicy {
        public static final int MIN_COOLDOWN_TICKS = 1;
        public static final int MAX_SETTLE_TICKS = 6;

        public enum StepDecision {
            DONE,
            WAIT_SETTLE,
            READY_NEXT_CLICK
        }

        private PacingPolicy() {}

        public static StepDecision evaluateSettleTick(int settleTicksElapsed,
                                                      int countBeforeClick,
                                                      int currentCount,
                                                      int initialCount,
                                                      int expectedOutputCount) {
            if (currentCount - initialCount >= expectedOutputCount) {
                return StepDecision.DONE;
            }
            if (settleTicksElapsed <= MIN_COOLDOWN_TICKS) {
                return StepDecision.WAIT_SETTLE;
            }
            if (currentCount > countBeforeClick) {
                return StepDecision.READY_NEXT_CLICK;
            }
            if (settleTicksElapsed < MAX_SETTLE_TICKS) {
                return StepDecision.WAIT_SETTLE;
            }
            return StepDecision.READY_NEXT_CLICK;
        }
    }

    private enum Phase {
        WALK_TO_WATER,
        FILL_CONTAINER,
        SETTLE
    }

    private final int expectedOutputCount;
    private final Set<BlockPos3> triedSources = new HashSet<>();
    private final Set<BlockPos3> dryTanks = new HashSet<>();
    private WorldStation station;
    private int consecutiveMisses;
    private final ItemKey inputKey;
    private final ItemKey outputKey;

    private Phase phase = Phase.WALK_TO_WATER;
    private boolean pathStarted;
    private int walkTicks;
    private int pathAttempts;
    private int settleElapsedTicks;
    private int countBeforeClick;
    private int swapWaitTicks;
    private int waterRegenWaitTicks;
    private int initialOutputCount = -1;
    private int attempts;
    private int vantageRewalks;
    private BlockPos3 activeLiquidPos;
    private static final int SERVER_CONFIRM_SETTLE_TICKS = 5;
    private String failureReason = "";

    public WaterFillAction(ProductionPlan.PlannedStage stage) {
        this.expectedOutputCount = stage.expectedOutputCount;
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

    // 炼药锅补水也通过同一条取水路径，避免两边识别不同的容器。
    WaterFillAction(ItemKey emptyBucket, ItemKey filledBucket) {
        this.inputKey = emptyBucket;
        this.outputKey = filledBucket;
        this.expectedOutputCount = 1;
    }

    private Status tryNextSource(Minecraft mc) {
        BaritoneEngine.get().cancel();
        if (station != null) triedSources.add(station.pos);
        WorldStation next = StationRegistry.get().nextWaterSource(mc.theWorld,
                InputOverrideHandler.getPlayerFeet(mc.thePlayer), triedSources, dryTanks);
        if (next == null) {
            failureReason = com.gtnhrts.client.RtsI18n.zhEn("没有其他可用水源", "No other usable water source")
                    + " (" + failureReason + ")";
            return Status.FAILED;
        }
        GtnhRtsMod.LOG.info("[WaterFill] {} -> {} ({})", station.pos, next.pos, failureReason);
        station = next;
        phase = Phase.WALK_TO_WATER;
        activeLiquidPos = null;
        pathStarted = false;
        walkTicks = pathAttempts = vantageRewalks = consecutiveMisses = waterRegenWaitTicks = 0;
        settleElapsedTicks = swapWaitTicks = 0;
        failureReason = "";
        return Status.RUNNING;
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
        if (inputKey == null || outputKey == null) {
            failureReason = "Invalid water-fill stage";
            return Status.FAILED;
        }
        if (initialOutputCount < 0) {
            station = StationRegistry.get().nextWaterSource(mc.theWorld, InputOverrideHandler.getPlayerFeet(mc.thePlayer), triedSources, dryTanks);
            if (station == null) {
                failureReason = com.gtnhrts.client.RtsI18n.zhEn("找不到能装一桶水的水源", "No usable source for a bucket of water");
                return Status.FAILED;
            }
            initialOutputCount = countInInv(mc, outputKey);
        }
        int currentCount = countInInv(mc, outputKey);
        int produced = currentCount - initialOutputCount;
        if (produced >= expectedOutputCount && (attempts == 0 || settleElapsedTicks >= SERVER_CONFIRM_SETTLE_TICKS)) {
            BaritoneEngine.get().cancel();
            selectSafeNonFluidHotbarSlot(mc);
            GtnhRtsMod.LOG.info("[WaterFill] Filled {}x {} cleanly from @{}",
                    produced, outputKey.displayName, station.pos);
            return Status.DONE;
        }

        if (com.gtnhrts.execution.HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return Status.RUNNING;
        if (phase != Phase.SETTLE) com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);

        BlockPos3 pos = activeLiquidPos != null ? activeLiquidPos : station.pos;
        Block targetBlock = mc.theWorld.getBlock(pos.x, pos.y, pos.z);
        boolean targetIsLiquid = isLiquidPoolStation(targetBlock) || isLiquidPoolStation(mc.theWorld.getBlock(station.pos.x, station.pos.y, station.pos.z));
        switch (phase) {
            case WALK_TO_WATER: {
                BlockPos3 aimPos = pos;
                if (targetIsLiquid && (targetBlock != Blocks.water || mc.theWorld.getBlockMetadata(pos.x, pos.y, pos.z) != 0)) {
                    BlockPos3 still = findNearbyStillWater(mc, station.pos);
                    if (still != null) {
                        aimPos = still;
                        activeLiquidPos = still;
                    }
                }
                InputOverrideHandler.AimHit directAim = targetIsLiquid
                        ? findVerifiedLiquidSourceAim(mc, aimPos, true)
                        : InputOverrideHandler.findReachableBlockHit(mc, aimPos, false);
                if (directAim != null) {
                    boolean wasMoving = pathStarted || walkTicks > 0
                            || Math.abs(mc.thePlayer.motionX) > 0.004D
                            || Math.abs(mc.thePlayer.motionZ) > 0.004D;
                    BaritoneEngine.get().cancel();
                    pathStarted = false;
                    walkTicks = 0;
                    pathAttempts = 0;
                    phase = Phase.FILL_CONTAINER;
                    if (wasMoving) {
                        // 停稳后先等 1 tick，确保 C04PacketPlayerPosition 位置包先于 sendUseItem 发往服务端！
                        swapWaitTicks = Math.max(swapWaitTicks, 1);
                        return Status.RUNNING;
                    }
                    return performFillStep(mc, aimPos, mc.theWorld.getBlock(aimPos.x, aimPos.y, aimPos.z), targetIsLiquid);
                }
                walkTicks++;
                if (walkTicks > 600) {
                    BaritoneEngine.get().cancel();
                    failureReason = "Timed out walking to Water Source at " + pos;
                    return tryNextSource(mc);
                }
                if (!pathStarted) {
                    if (pathAttempts >= 5) {
                        failureReason = "Cannot reach Water Source at " + pos;
                        return tryNextSource(mc);
                    }
                    pathStarted = true;
                    boolean retry = pathAttempts > 0 || vantageRewalks > 0;
                    pathAttempts++;
                    BlockPos3 vantage = targetIsLiquid
                            ? findWaterStandVantage(mc, aimPos, retry)
                            : InputOverrideHandler.findBestLineOfSightStandPos(mc, aimPos, retry);
                    if (vantage != null) {
                        BaritoneEngine.get().setGoalAndPath(Goals.block(vantage));
                    } else {
                        BaritoneEngine.get().setGoalAndPath(Goals.near(aimPos.x, aimPos.y, aimPos.z, 2));
                    }
                } else if (!BaritoneEngine.get().isBusy()) {
                    pathStarted = false;
                    InputOverrideHandler.AimHit arrivedAim = targetIsLiquid
                            ? findVerifiedLiquidSourceAim(mc, aimPos, true)
                            : InputOverrideHandler.findReachableBlockHit(mc, aimPos, false);
                    if (arrivedAim != null
                            || (!targetIsLiquid && mc.thePlayer.getDistanceSq(aimPos.x + 0.5, aimPos.y + 0.5, aimPos.z + 0.5) <= 20.25)) {
                        walkTicks = 0;
                        pathAttempts = 0;
                        swapWaitTicks = Math.max(swapWaitTicks, 1);
                        phase = Phase.FILL_CONTAINER;
                        return Status.RUNNING;
                    }
                    if (pathAttempts >= 5) {
                        failureReason = "Cannot reach Water Source at " + pos;
                        return tryNextSource(mc);
                    }
                }
                return Status.RUNNING;
            }

            case FILL_CONTAINER: {
                return performFillStep(mc, pos, targetBlock, targetIsLiquid);
            }

            case SETTLE: {
                settleElapsedTicks++;
                int nowCount = countInInv(mc, outputKey);
                if (!targetIsLiquid && nowCount <= countBeforeClick
                        && com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    // 对水量不足 1000 mB 的 Railcraft 蓄水池右键会打开 GuiTank 界面，而无法装满水桶
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    failureReason = com.gtnhrts.client.RtsI18n.zhEn(
                            "集水器当前水量不足 1000 mB，无法直接接水: " + pos,
                            "Water collector currently holds < 1000 mB water at " + pos);
                    dryTanks.add(StationRegistry.waterTankIdentity(mc.theWorld, station.pos));
                    return tryNextSource(mc);
                }
                PacingPolicy.StepDecision dec = PacingPolicy.evaluateSettleTick(
                        settleElapsedTicks, countBeforeClick, nowCount, initialOutputCount, expectedOutputCount);
                if (dec == PacingPolicy.StepDecision.DONE) {
                    if (settleElapsedTicks < SERVER_CONFIRM_SETTLE_TICKS) {
                        return Status.RUNNING;
                    }
                    selectSafeNonFluidHotbarSlot(mc);
                    GtnhRtsMod.LOG.info("[WaterFill] Filled {}x {} cleanly from @{}",
                            nowCount - initialOutputCount, outputKey.displayName, pos);
                    return Status.DONE;
                }
                if (dec == PacingPolicy.StepDecision.WAIT_SETTLE) {
                    return Status.RUNNING;
                }
                int nowProduced = nowCount - initialOutputCount;
                if (nowCount > countBeforeClick) consecutiveMisses = 0;
                else if (++consecutiveMisses >= 3) {
                    failureReason = "Water source at " + pos + " did not fill " + inputKey.displayName
                            + " (got " + nowProduced + "/" + expectedOutputCount + ")";
                    if (!targetIsLiquid) dryTanks.add(StationRegistry.waterTankIdentity(mc.theWorld, station.pos));
                    return tryNextSource(mc);
                }
                phase = Phase.FILL_CONTAINER;
                if (nowCount > countBeforeClick) {
                    // 服务端已同步装满水的容器 -> 原地站定状态下立即触发下一次打水点击（仅需 2-3 tick/单元！）
                    return performFillStep(mc, pos, targetBlock, targetIsLiquid);
                }
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private Status performFillStep(Minecraft mc, BlockPos3 pos, Block targetBlock, boolean targetIsLiquid) {
        if (mc.currentScreen != null
                && !com.gtnhrts.execution.HeadlessContainerHelper.isHeadlessHostScreen(mc)) {
            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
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
            swapWaitTicks = 2;
            return Status.RUNNING;
        }
        if (mc.thePlayer.inventory.currentItem != slot) {
            mc.thePlayer.inventory.currentItem = slot;
            mc.playerController.updateController();
            swapWaitTicks = 1;
            return Status.RUNNING;
        }
        mc.playerController.updateController();
        ItemStack held = mc.thePlayer.inventory.getCurrentItem();
        if (held == null || held.stackSize <= 0
                || !ItemKeyAdapter.stackMatches(held, inputKey)
                || ItemKeyAdapter.getContainedFluid(held) != null) {
            // 防泼水守卫：严禁在手持已装满水的水桶时发送右键（否则会把水泼在地上！）
            swapWaitTicks = 1;
            return Status.RUNNING;
        }
        if (held.stackSize > 1 && !hasRoomForFilledResult(mc)) {
            failureReason = "Inventory full: need 1 free slot to fill stacked " + inputKey.displayName;
            return Status.FAILED;
        }

        if (targetIsLiquid) {
            if (targetBlock != Blocks.water || mc.theWorld.getBlockMetadata(pos.x, pos.y, pos.z) != 0) {
                // 优先在同一个水源坐标上最多等待 16 tick，让 2x2 无限水池自然再生水源方块
                // （MC 1.7.10 中水源再生仅需 5 tick），避免连续抽干第二个对角破坏无限水！
                if (++waterRegenWaitTicks <= 16) {
                    return Status.RUNNING;
                }
                waterRegenWaitTicks = 0;
                BlockPos3 nearbyStill = findNearbyStillWater(mc, station.pos);
                if (nearbyStill != null) {
                    pos = nearbyStill;
                    activeLiquidPos = nearbyStill;
                } else {
                    failureReason = "Water block at " + pos + " is flowing (not a source block)";
                    return tryNextSource(mc);
                }
            } else {
                waterRegenWaitTicks = 0;
            }
        }
        InputOverrideHandler.AimHit aim = targetIsLiquid
                ? findVerifiedLiquidSourceAim(mc, pos, false)
                : InputOverrideHandler.findReachableBlockHit(mc, pos, false);
        if (targetIsLiquid && aim == null) {
            aim = findVerifiedLiquidSourceAim(mc, pos, true);
        }
        if (aim == null) {
            if (++vantageRewalks > 5) {
                failureReason = "Cannot obtain unobstructed line-of-sight to Water Source at " + pos;
                return tryNextSource(mc);
            }
            pathStarted = false;
            walkTicks = 0;
            pathAttempts = 0;
            phase = Phase.WALK_TO_WATER;
            return Status.RUNNING;
        }
        Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
        Rotation rot = aim != null
                ? aim.rotation
                : Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                        pos.x + 0.5, pos.y + 0.5, pos.z + 0.5);
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                    rot.yaw, rot.pitch, mc.thePlayer.onGround));
        }

        countBeforeClick = countInInv(mc, outputKey);
        if (targetIsLiquid) {
            if (held.getItem() instanceof net.minecraftforge.fluids.IFluidContainerItem && aim.hit != null) {
                // IC2 通用流体单元（UFC）通过 onItemUse（即 onPlayerRightClick）直接舀取世界水源方块！
                boolean used = mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                        aim.hit.blockX, aim.hit.blockY, aim.hit.blockZ, aim.hit.sideHit, aim.hit.hitVec);
                ItemStack after = mc.thePlayer.inventory.getCurrentItem();
                if (!used && after != null && after.stackSize > 0
                        && ItemKeyAdapter.stackMatches(after, inputKey)
                        && ItemKeyAdapter.getContainedFluid(after) == null) {
                    InputOverrideHandler.sendUseItemFacing(mc, after, rot);
                }
            } else {
                InputOverrideHandler.sendUseItemFacing(mc, held, rot);
            }
        } else {
            // Railcraft 的 TileTankWater.canDrain(UP) 返回 false -> 始终优先点击水平侧面取水！
            int side = (aim != null && aim.hit != null && aim.hit.sideHit >= 2)
                    ? aim.hit.sideHit : chooseHorizontalSide(pos, eye);
            Vec3 hitVec = (aim != null && aim.hit != null && aim.hit.sideHit >= 2)
                    ? aim.hit.hitVec
                    : Vec3.createVectorHelper(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5);
            com.gtnhrts.execution.HeadlessContainerHelper.markAutoNonGuiInteraction(800L);
            if (attempts == 0) {
                GtnhRtsMod.LOG.info("[WaterFill] Right-clicking {} @{} side={} with {}x {}",
                        targetBlock != null ? targetBlock.getUnlocalizedName() : "?",
                        pos, side, held.stackSize, held.getDisplayName());
            }
            mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                    pos.x, pos.y, pos.z, side, hitVec);
        }
        attempts++;
        settleElapsedTicks = 0;
        phase = Phase.SETTLE;
        return Status.RUNNING;
    }

    private boolean isLiquidPoolStation(Block targetBlock) {
        if (targetBlock == Blocks.water || targetBlock == Blocks.flowing_water) return true;
        if (targetBlock == null || targetBlock == Blocks.air) {
            return station != null && station.type == com.gtnhrts.world.StationType.WATER_SOURCE;
        }
        return false;
    }

    /**
     * 同时校验服务端等效眼高（{@code minY + 1.62}）与 MC 1.7.10 客户端
     * {@code Item.getMovingObjectPositionFromPlayer} 眼高（{@code posY + 0.12 = minY + 1.74}）
     * 发出的射线均能无遮挡地命中静止的原版水源方块 {@code Blocks.water}（{@code meta == 0}）。
     */
    private static InputOverrideHandler.AimHit findVerifiedLiquidSourceAim(Minecraft mc,
                                                                           BlockPos3 waterPos,
                                                                           boolean allowAdjacentFallback) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || waterPos == null) return null;
        double rawReach = mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5D;
        double reach = Math.min(4.0D, Math.max(3.2D, rawReach - 0.4D));
        Vec3 eyeServer = InputOverrideHandler.getEyePosition(mc.thePlayer);
        Vec3 eyeClientItem = Vec3.createVectorHelper(
                mc.thePlayer.posX,
                mc.thePlayer.posY + (mc.thePlayer.getEyeHeight() - mc.thePlayer.getDefaultEyeHeight()),
                mc.thePlayer.posZ);

        BlockPos3[] targets = new BlockPos3[5];
        int tCount = 0;
        targets[tCount++] = waterPos;
        if (allowAdjacentFallback) {
            int[][] adj = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int[] d : adj) {
                int nx = waterPos.x + d[0], ny = waterPos.y, nz = waterPos.z + d[1];
                if (mc.theWorld.getBlock(nx, ny, nz) == Blocks.water
                        && mc.theWorld.getBlockMetadata(nx, ny, nz) == 0) {
                    targets[tCount++] = new BlockPos3(nx, ny, nz);
                }
            }
        }

        double[][] offsets = {
                {0.50, 0.85, 0.50},
                {0.50, 0.55, 0.50},
                {0.28, 0.85, 0.28},
                {0.72, 0.85, 0.28},
                {0.28, 0.85, 0.72},
                {0.72, 0.85, 0.72},
                {0.50, 0.92, 0.50}
        };
        for (int ti = 0; ti < tCount; ti++) {
            BlockPos3 tp = targets[ti];
            if (mc.theWorld.getBlock(tp.x, tp.y, tp.z) != Blocks.water
                    || mc.theWorld.getBlockMetadata(tp.x, tp.y, tp.z) != 0) {
                continue;
            }
            for (double[] off : offsets) {
                double tx = tp.x + off[0];
                double ty = tp.y + off[1];
                double tz = tp.z + off[2];
                double dx = tx - eyeServer.xCoord, dy = ty - eyeServer.yCoord, dz = tz - eyeServer.zCoord;
                if (dx * dx + dy * dy + dz * dz > reach * reach) continue;
                Rotation rot = Rotation.lookAt(eyeServer.xCoord, eyeServer.yCoord, eyeServer.zCoord, tx, ty, tz);
                net.minecraft.util.MovingObjectPosition hitSrv =
                        InputOverrideHandler.rayTraceFromEye(mc.theWorld, eyeServer, rot, reach, true);
                if (!isStillWaterBlockHit(mc.theWorld, hitSrv)) continue;
                net.minecraft.util.MovingObjectPosition hitCli =
                        InputOverrideHandler.rayTraceFromEye(mc.theWorld, eyeClientItem, rot, reach, true);
                if (!isStillWaterBlockHit(mc.theWorld, hitCli)) continue;
                return new InputOverrideHandler.AimHit(rot, hitSrv);
            }
        }
        return null;
    }

    private static boolean isStillWaterBlockHit(net.minecraft.world.World world,
                                                net.minecraft.util.MovingObjectPosition hit) {
        return hit != null
                && hit.typeOfHit == net.minecraft.util.MovingObjectPosition.MovingObjectType.BLOCK
                && world.getBlock(hit.blockX, hit.blockY, hit.blockZ) == Blocks.water
                && world.getBlockMetadata(hit.blockX, hit.blockY, hit.blockZ) == 0;
    }

    private boolean hasRoomForFilledResult(Minecraft mc) {
        int scanLen = com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || st.stackSize <= 0) {
                return true;
            }
            if (!outputKey.isFluid() && ItemKeyAdapter.stackMatches(st, outputKey)
                    && st.stackSize < st.getMaxStackSize()) {
                return true;
            }
        }
        return false;
    }

    private static BlockPos3 findWaterStandVantage(Minecraft mc, BlockPos3 waterPos, boolean excludeCurrentFeet) {
        if (mc == null || mc.theWorld == null || waterPos == null) return null;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        BlockPos3 best = null;
        double bestDist = Double.MAX_VALUE;
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                if (dx == 0 && dz == 0) continue;
                if (dx * dx + dz * dz > 16) continue;
                for (int dy = -2; dy <= 4; dy++) {
                    int sx = waterPos.x + dx;
                    int sy = waterPos.y + dy;
                    int sz = waterPos.z + dz;
                    if (excludeCurrentFeet && feet != null && sx == feet.x && sy == feet.y && sz == feet.z) {
                        continue;
                    }
                    if (!InputOverrideHandler.isStandableTile(mc.theWorld, sx, sy, sz)) continue;
                    Block b0 = mc.theWorld.getBlock(sx, sy, sz);
                    if (b0 == Blocks.water || b0 == Blocks.flowing_water) continue;
                    double standFeetY = InputOverrideHandler.resolveStandSurfaceY(mc.theWorld, sx, sy, sz);
                    Vec3 eyeSrv = Vec3.createVectorHelper(sx + 0.5, standFeetY + 1.62, sz + 0.5);
                    Vec3 eyeCli = Vec3.createVectorHelper(sx + 0.5, standFeetY + 1.74, sz + 0.5);
                    InputOverrideHandler.AimHit hitSrv =
                            InputOverrideHandler.findReachableBlockHitFrom(mc.theWorld, eyeSrv, waterPos, 4.1D, true);
                    if (hitSrv == null || !isStillWaterBlockHit(mc.theWorld, hitSrv.hit)) continue;
                    net.minecraft.util.MovingObjectPosition hitCli =
                            InputOverrideHandler.rayTraceFromEye(mc.theWorld, eyeCli, hitSrv.rotation, 4.5D, true);
                    if (!isStillWaterBlockHit(mc.theWorld, hitCli)) continue;
                    BlockPos3 cand = new BlockPos3(sx, sy, sz);
                    double d = feet != null ? cand.distSq(feet) : (dx * dx + dz * dz);
                    if (d < bestDist) {
                        bestDist = d;
                        best = cand;
                    }
                }
            }
        }
        return best;
    }

    private static BlockPos3 findNearbyStillWater(Minecraft mc, BlockPos3 center) {
        if (mc == null || mc.theWorld == null || center == null) return null;
        BlockPos3 fallback = null;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int x = center.x + dx;
                int y = center.y;
                int z = center.z + dz;
                if (mc.theWorld.getBlock(x, y, z) == Blocks.water && mc.theWorld.getBlockMetadata(x, y, z) == 0) {
                    Block above = mc.theWorld.getBlock(x, y + 1, z);
                    if (above != null && above != Blocks.air && above.getMaterial().blocksMovement()) continue;
                    BlockPos3 cand = new BlockPos3(x, y, z);
                    if (findVerifiedLiquidSourceAim(mc, cand, false) != null) {
                        return cand;
                    }
                    if (fallback == null) {
                        fallback = cand;
                    }
                }
            }
        }
        return fallback;
    }

    private static int chooseHorizontalSide(BlockPos3 pos, Vec3 eye) {
        double dx = eye.xCoord - (pos.x + 0.5);
        double dz = eye.zCoord - (pos.z + 0.5);
        if (Math.abs(dx) >= Math.abs(dz)) {
            return dx >= 0 ? 5 : 4; // 东 (EAST) : 西 (WEST)
        }
        return dz >= 0 ? 3 : 2; // 南 (SOUTH) : 北 (NORTH)
    }

    private int findInputSlot(Minecraft mc) {
        int scanLen = com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, inputKey)
                    && ItemKeyAdapter.getContainedFluid(st) == null) {
                return i;
            }
        }
        return -1;
    }

    private static int countInInv(Minecraft mc, ItemKey key) {
        if (mc == null || mc.thePlayer == null || key == null) return 0;
        int sum = 0;
        int scanLen = com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        if (key.isFluid()) {
            String wantFluid = key.getFluidName();
            for (int i = 0; i < scanLen; i++) {
                ItemStack st = mc.thePlayer.inventory.mainInventory[i];
                if (st == null || st.stackSize <= 0) continue;
                net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
                if (fs != null && fs.getFluid() != null && fs.amount > 0
                        && fs.getFluid().getName().equalsIgnoreCase(wantFluid)) {
                    sum += fs.amount * st.stackSize;
                }
            }
            return sum;
        }
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, key)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private static void selectSafeNonFluidHotbarSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return;
        int cur = mc.thePlayer.inventory.currentItem;
        ItemStack held = (cur >= 0 && cur < 9) ? mc.thePlayer.inventory.mainInventory[cur] : null;
        if (held == null || (!(held.getItem() instanceof net.minecraft.item.ItemBucket)
                && ItemKeyAdapter.getContainedFluid(held) == null)) {
            return;
        }
        for (int i = 0; i < 9; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || (!(st.getItem() instanceof net.minecraft.item.ItemBucket)
                    && ItemKeyAdapter.getContainedFluid(st) == null)) {
                mc.thePlayer.inventory.currentItem = i;
                if (mc.playerController != null) {
                    mc.playerController.updateController();
                }
                return;
            }
        }
    }

    @Override
    public void cancel(Minecraft mc) {
        BaritoneEngine.get().cancel();
    }

    @Override
    public String getStatusText() {
        return com.gtnhrts.client.RtsI18n.zhEn("集水装填 -> ", "Scooping Water -> ")
                + (outputKey != null ? outputKey.displayName : "?") + (station != null ? " @" + station.pos : "");
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }
}
