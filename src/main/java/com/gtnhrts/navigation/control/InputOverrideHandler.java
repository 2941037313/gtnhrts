package com.gtnhrts.navigation.control;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.building.projection.ProjectionMath;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.mixin.early.MixinPlayerControllerMP;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Rotation;
import com.gtnhrts.navigation.pathing.FlightMotion;
import com.gtnhrts.navigation.pathing.MobilityMath;
import com.gtnhrts.navigation.world.GtnhMobilityInspector;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.item.ItemStack;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MovementInput;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.EnumMap;
import java.util.Map;

/**
 * 合规的 1.7.10 玩家移动输入、视角转动、挖掘方块与方块交互控制器。
 * 绝不瞬移或绕过触及距离限制；所有操作均通过标准 MovementInput 与 PlayerControllerMP 执行。
 */
public final class InputOverrideHandler {
    public enum Input {
        MOVE_FORWARD,
        MOVE_BACK,
        MOVE_LEFT,
        MOVE_RIGHT,
        JUMP,
        SNEAK,
        SPRINT,
        CLICK_LEFT,
        CLICK_RIGHT
    }

    private final Map<Input, Boolean> forcedInputs = new EnumMap<>(Input.class);
    private float moveThrottle = 1;
    private Rotation lookTarget;
    private Rotation visualWalkTarget;
    private Rotation savedRotation;
    private boolean silentLook;
    private boolean miningFreeLook;
    private boolean smoothWalkMode;
    private boolean didBreakLastTick;
    private BlockPos3 expectedBreakTarget;
    private int breakingX = Integer.MIN_VALUE;
    private int breakingY = Integer.MIN_VALUE;
    private int breakingZ = Integer.MIN_VALUE;
    private int rightClickCooldown;
    private boolean boostKeyResolved;
    private Object cachedBoostKey;

    public InputOverrideHandler() {
        NavigationInputBridge.setPlayerUpdateCallbacks(this::onPrePlayerUpdate, this::onPostPlayerUpdate);
    }

    public void setMiningFreeLook(boolean enabled) {
        this.miningFreeLook = enabled;
    }

    public boolean keepsPlayerView() {
        return !AutoInputGuard.ScreenLockPolicy.allowsCameraTurn(
                RtsConfig.automationCamera, miningFreeLook, TaskManager.get().isProductionControlActive());
    }

    public void faceInteraction(EntityPlayerSP player, Rotation rotation) {
        if (keepsPlayerView()) return;
        player.rotationYaw = MobilityMath.unwrapYawRelativeTo(
                player.prevRotationYaw, rotation.yaw);
        player.rotationPitch = rotation.pitch;
    }

    /**
     * 立即向服务端同步客户端玩家当前精确坐标与目标朝向（FIX-025 / BUG-022），
     * 确保 {@code ItemBucket.onItemRightClick} / {@code sendUseItem} 在服务端基于完全一致的眼部坐标与视线执行射线检测。
     */
    public static void syncPlayerPosAndLookPacket(Minecraft mc, Rotation rotation) {
        if (mc == null || mc.thePlayer == null || mc.getNetHandler() == null || rotation == null) return;
        EntityPlayerSP player = mc.thePlayer;
        if (player.ridingEntity == null && player.boundingBox != null) {
            // 未骑乘时发送 C06PacketPlayerPosLook，确保服务端眼部坐标与目标视线完全一致
            mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C06PacketPlayerPosLook(
                    player.posX, player.boundingBox.minY, player.posY, player.posZ,
                    rotation.yaw, rotation.pitch, player.onGround));
        } else {
            // 骑乘载具或无碰撞箱时仅发 C05PacketPlayerLook 同步朝向，避免违反服务端骑乘移动包校验
            mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                    rotation.yaw, rotation.pitch, player.onGround));
        }
    }

    /**
     * 纯 Java 可无头测试的双端潜行右键状态机契约（FIX-063 / FIX-064）：
     * 在 MC 1.7.10 中，客户端 {@code EntityPlayerSP.isSneaking()} 直接读取 {@code movementInput.sneak && !sleeping}
     * 而完全忽略 {@code Entity.setSneaking(true)} 及 {@code C0BPacketEntityAction}。
     * 若仅发 {@code C0B(1)} 包而不同步置位客户端 {@code movementInput.sneak = true}，客户端 {@code PlayerControllerMP.onPlayerRightClick}
     * 会以非潜行态调用 {@code BlockMachines.onBlockActivated} 并拿到 {@code true}，从而提前中止客户端本地 {@code ItemBlock} 放置！
     */
    public static final class SneakRightClickPolicy {
        private SneakRightClickPolicy() {}

        /** 判断本次右键前后是否需要向服务端成对补发 {@code C0BPacketEntityAction(1/2)} 潜行状态切换包。 */
        public static boolean shouldSendSneakPackets(boolean forceSneak, boolean wasAlreadySneaking) {
            return forceSneak && !wasAlreadySneaking;
        }

        /** 计算调用 {@code onPlayerRightClick} 期间客户端 {@code movementInput.sneak} 应持有的有效潜行布尔值。 */
        public static boolean effectiveClientSneakDuringClick(boolean forceSneak, boolean wasMovementSneak) {
            return forceSneak || wasMovementSneak;
        }

        /** 计算 {@code onPlayerRightClick} 返回后客户端 {@code movementInput.sneak} 应还原的潜行布尔值。 */
        public static boolean restoredMovementSneakAfterClick(boolean wasMovementSneak) {
            return wasMovementSneak;
        }
    }

    /**
     * 执行客户端与服务端双端严格同步的潜行（或常规）方块表面右键点击（FIX-063 / FIX-064）。
     * 当 {@code forceSneak == true} 时，在 {@code onPlayerRightClick} 调用窗口内原子化同步置位
     * {@code player.movementInput.sneak}、{@code player.setSneaking(true)} 与 {@code C0BPacketEntityAction(1)}，
     * 并在 {@code finally} 中无条件还原潜行输入与 {@code C0BPacketEntityAction(2)}，杜绝误开机器/仓室界面或残留潜行状态。
     */
    public static boolean rightClickBlockWithSneak(Minecraft mc,
                                                   ItemStack held,
                                                   int blockX,
                                                   int blockY,
                                                   int blockZ,
                                                   int sideHit,
                                                   Vec3 hitVec,
                                                   boolean forceSneak) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || mc.playerController == null) {
            return false;
        }
        EntityPlayerSP player = mc.thePlayer;
        boolean prevMoveSneak = player.movementInput != null && player.movementInput.sneak;
        boolean prevPlayerSneak = player.isSneaking();
        boolean sendPackets = SneakRightClickPolicy.shouldSendSneakPackets(forceSneak, prevPlayerSneak);
        try {
            if (forceSneak) {
                if (player.movementInput != null) {
                    player.movementInput.sneak = SneakRightClickPolicy.effectiveClientSneakDuringClick(true, prevMoveSneak);
                }
                player.setSneaking(true);
                if (sendPackets && mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(
                            new net.minecraft.network.play.client.C0BPacketEntityAction(player, 1));
                }
            }
            return mc.playerController.onPlayerRightClick(
                    player, mc.theWorld, held, blockX, blockY, blockZ, sideHit, hitVec);
        } finally {
            if (forceSneak) {
                if (player.movementInput != null) {
                    player.movementInput.sneak = SneakRightClickPolicy.restoredMovementSneakAfterClick(prevMoveSneak);
                }
                player.setSneaking(prevPlayerSneak);
                if (sendPackets && mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(
                            new net.minecraft.network.play.client.C0BPacketEntityAction(player, 2));
                }
            }
        }
    }

    /** 水桶射线和方向性方块会读取客户端朝向。只在交互调用期间借用，异常时也要还原。 */
    public static boolean withInteractionLook(EntityPlayerSP player, Rotation rotation, java.util.function.BooleanSupplier action) {
        float yaw = player.rotationYaw;
        float pitch = player.rotationPitch;
        try {
            player.rotationYaw = rotation.yaw;
            player.rotationPitch = rotation.pitch;
            return action.getAsBoolean();
        } finally {
            player.rotationYaw = yaw;
            player.rotationPitch = pitch;
        }
    }

    public static boolean rightClickBlockWithSneak(Minecraft mc, ItemStack held, AimHit aim, boolean forceSneak) {
        if (mc == null || mc.thePlayer == null || aim == null || aim.hit == null) return false;
        return withInteractionLook(mc.thePlayer, aim.rotation, () -> {
            syncPlayerPosAndLookPacket(mc, aim.rotation);
            return rightClickBlockWithSneak(mc, held, aim.hit.blockX, aim.hit.blockY, aim.hit.blockZ,
                    aim.hit.sideHit, aim.hit.hitVec, forceSneak);
        });
    }

    public static void sendUseItemFacing(Minecraft mc, ItemStack stack, Rotation rotation) {
        sendUseItemFacingWithSneak(mc, stack, rotation, false);
    }

    /** 原子化同步客户端与服务端潜行包（C0B 1/2）并执行右键使用物品（如 TC4 潜行用法杖清空坩埚）。 */
    public static void sendUseItemFacingWithSneak(Minecraft mc, ItemStack stack, Rotation rotation, boolean forceSneak) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || mc.playerController == null) return;
        EntityPlayerSP player = mc.thePlayer;
        boolean prevMoveSneak = player.movementInput != null && player.movementInput.sneak;
        boolean prevPlayerSneak = player.isSneaking();
        boolean sendPackets = SneakRightClickPolicy.shouldSendSneakPackets(forceSneak, prevPlayerSneak);
        try {
            if (forceSneak) {
                if (player.movementInput != null) {
                    player.movementInput.sneak = SneakRightClickPolicy.effectiveClientSneakDuringClick(true, prevMoveSneak);
                }
                player.setSneaking(true);
                if (sendPackets && mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(
                            new net.minecraft.network.play.client.C0BPacketEntityAction(player, 1));
                }
            }
            withInteractionLook(player, rotation, () -> {
                syncPlayerPosAndLookPacket(mc, rotation);
                return mc.playerController.sendUseItem(player, mc.theWorld, stack);
            });
        } finally {
            if (forceSneak) {
                if (player.movementInput != null) {
                    player.movementInput.sneak = SneakRightClickPolicy.restoredMovementSneakAfterClick(prevMoveSneak);
                }
                player.setSneaking(prevPlayerSneak);
                if (sendPackets && mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(
                            new net.minecraft.network.play.client.C0BPacketEntityAction(player, 2));
                }
            }
        }
    }

    public void setInput(Input input, boolean state) {
        if (state) {
            forcedInputs.put(input, Boolean.TRUE);
        } else {
            forcedInputs.remove(input);
        }
    }

    // 路径执行器会逐帧重设方向键。调用方要求的潜行须独立于路径按键，停止控制时一并释放。
    private boolean carefulWalk;
    private boolean walkOnly;

    /** 由整段任务持有。切换路径或临时停步不能解除，结束或暂停任务时由调用方释放。 */
    public boolean walkOnly() { return walkOnly; }

    public void setWalkOnly(boolean enabled) {
        walkOnly = enabled;
    }

    public void setCarefulWalk(boolean enabled) {
        carefulWalk = enabled;
    }

    /** 原版浸水判定会在水面起伏时短暂变假。脚还泡在水里时继续游，避免反复松开跳跃键。 */
    public static boolean swimming(EntityPlayerSP player, BlockPos3 feet) {
        return !player.isOnLadder() && (player.isInWater()
                || !player.onGround && !player.capabilities.isFlying
                && player.worldObj.getBlock(feet.x, feet.y, feet.z).getMaterial() == net.minecraft.block.material.Material.water);
    }

    public void setSwimming(boolean inWater) {
        setInput(Input.JUMP, inWater && !walkOnly && !isForced(Input.SNEAK));
    }

    public boolean isForced(Input input) {
        if (carefulWalk && input == Input.SNEAK) return true;
        if (walkOnly && (input == Input.SPRINT || input == Input.JUMP)) return false;
        if (carefulWalk && input == Input.SPRINT) return false;
        return Boolean.TRUE.equals(forcedInputs.get(input));
    }

    public void clearAllKeys() {
        expectedBreakTarget = null;
        moveThrottle = 1;
        forcedInputs.clear();
        NavigationInputBridge.clearForcedKeys();
    }

    public void setGroundMovement(float yaw, float forward, boolean sprint) {
        moveThrottle = Math.min(1, Math.abs(forward));
        setInput(Input.MOVE_FORWARD, forward > 0);
        setInput(Input.MOVE_BACK, forward < 0);
        setInput(Input.SPRINT, sprint && forward == 1);
        var aim = new Rotation(yaw, 0);
        setWalkLookTarget(aim, aim, RtsConfig.freeLook);
    }

    public void setFlightMovement(FlightMotion.Horizontal motion) {
        moveThrottle = Math.min(1, Math.abs(motion.forward()));
        setInput(Input.MOVE_FORWARD, motion.forward() > 0);
        setInput(Input.MOVE_BACK, motion.forward() < 0);
        setInput(Input.SPRINT, motion.sprint());
        if (moveThrottle == 0) {
            clearLookTarget();
        } else {
            Rotation aim = new Rotation(motion.yaw(), 0);
            setWalkLookTarget(aim, aim, RtsConfig.freeLook);
        }
    }

    public void aimToBreak(BlockPos3 pos, AimHit aim) {
        expectedBreakTarget = pos;
        setLookTarget(aim.rotation, false);
        setInput(Input.CLICK_LEFT, true);
    }

    public void aimToMine(BlockPos3 pos, AimHit aim, EntityPlayerSP player) {
        aimToMine(pos, aim, ToolSet1710.miningUse(player.getHeldItem()), player.isSneaking());
    }

    void aimToMine(BlockPos3 pos, AimHit aim, ToolSet1710.MiningUse use, boolean sneaking) {
        if (use == ToolSet1710.MiningUse.SNEAK) {
            setInput(Input.SNEAK, true);
            // 先让原版玩家更新发出潜行状态，再发首次挖掘。中途失去潜行也立即松开左键。
            if (!sneaking) {
                setInput(Input.CLICK_LEFT, false);
                return;
            }
        }
        if (use == ToolSet1710.MiningUse.REJECT) {
            setInput(Input.CLICK_LEFT, false);
            return;
        }
        aimToBreak(pos, aim);
    }

    public void setLookTarget(Rotation target, boolean silent) {
        this.lookTarget = target;
        this.visualWalkTarget = null;
        this.silentLook = silent;
        this.smoothWalkMode = false;
    }

    /**
     * 设置精确的物理移动朝向（{@code exactMoveTarget}，作用于 {@code moveFlying}/{@code jump}），
     * 同时配合平滑前瞻视觉镜头目标（{@code visualTarget}），消除 20Hz 视角顿挫与正北方向 &plusmn;180&deg; 跨越闪烁。
     */
    public void setWalkLookTarget(Rotation exactMoveTarget, Rotation visualTarget, boolean freeLookSilent) {
        this.lookTarget = exactMoveTarget;
        this.visualWalkTarget = visualTarget != null ? visualTarget : exactMoveTarget;
        this.silentLook = freeLookSilent;
        this.smoothWalkMode = true;
    }

    public void clearLookTarget() {
        this.lookTarget = null;
        this.visualWalkTarget = null;
        this.smoothWalkMode = false;
        NavigationInputBridge.setOverrideMoveYaw(null);
    }

    /** 导航到达一个格子时，调用方可能仍要求潜行。退出任务则直接 stopAll。 */
    public void finishPath(Minecraft mc) {
        if (!carefulWalk) {
            stopAll(mc);
            return;
        }
        clearAllKeys();
        clearLookTarget();
        stopBreaking(mc);
        tick(mc,false);
    }

    public void stopAll(Minecraft mc) {
        carefulWalk = false;
        clearAllKeys();
        clearLookTarget();
        stopBreaking(mc);
        NavigationInputBridge.setActive(false);
        if (mc != null && mc.thePlayer != null) restoreMovement(mc.thePlayer);
    }

    private static void restoreMovement(EntityPlayerSP player) {
        if (player.movementInput instanceof BotMovementInput bot) {
            bot.releaseSprint(player);
            player.moveForward = player.moveStrafing = 0;
            player.movementInput = bot.previous;
        }
    }

    /**
     * 返回 MC 1.7.10 中玩家脚部所在的整数方块坐标。
     * 注意：在 1.7.10 客户端 EntityPlayerSP 中，posY 为眼部高度，boundingBox.minY 才是脚底高度。
     * 对半砖/灵魂沙/箱子等支撑面（小数部分 >= 0.48）通过 floor(feetY + 0.52) 向上吸附，防止起点落入半砖内部！
     */
    public static BlockPos3 getPlayerFeet(EntityPlayerSP player) {
        if (player == null) {
            // 空指针保护：无头测试或跨维度切世界瞬间安全返回原点，防止 NPE
            return new BlockPos3(0, 0, 0);
        }
        double feetY = player.boundingBox != null ? player.boundingBox.minY : (player.posY - player.yOffset);
        return new BlockPos3(
                (int) Math.floor(player.posX),
                MobilityMath.computeFeetBlockY(feetY, player.onGround),
                (int) Math.floor(player.posZ)
        );
    }

    /** IC2 悬停背包会在双脚已接触地面时继续把 onGround 清掉。只认可实际有支撑的表面。 */
    public static boolean grounded(EntityPlayerSP player) {
        if (player.onGround) return true;
        if (player.capabilities.isFlying || player.boundingBox == null || Math.abs(player.motionY) > .10
                || !GtnhMobilityInspector.inspect(player).isHoverMode) return false;
        double y = player.boundingBox.minY;
        int x = (int) Math.floor(player.posX), z = (int) Math.floor(player.posZ);
        int layer = MobilityMath.computeFeetBlockY(y,true);
        return isStandableTile(player.worldObj,x,layer,z)
                && Math.abs(y - resolveStandSurfaceY(player.worldObj,x,layer,z)) <= .04;
    }

    public static Vec3 getEyePosition(EntityPlayerSP player) {
        // 在 1.7.10 客户端 EntityPlayerSP 中，posY 已经是眼部高度（minY + 1.62）
        double feetY = player.boundingBox != null ? player.boundingBox.minY : (player.posY - player.yOffset);
        double eyeHeight = player.isSneaking() ? 1.54 : 1.62;
        return Vec3.createVectorHelper(player.posX, feetY + eyeHeight, player.posZ);
    }

    public static MovingObjectPosition rayTraceFromPlayer(Minecraft mc, Rotation rot, double reach) {
        EntityPlayerSP player = mc.thePlayer;
        if (player == null || mc.theWorld == null) return null;
        return rayTraceFromEye(mc.theWorld, getEyePosition(player), rot, reach);
    }

    public static MovingObjectPosition rayTraceFromEye(net.minecraft.world.World world, Vec3 start, Rotation rot, double reach) {
        return rayTraceFromEye(world, start, rot, reach, false);
    }

    public static MovingObjectPosition rayTraceFromEye(net.minecraft.world.World world, Vec3 start, Rotation rot,
                                                       double reach, boolean stopOnLiquid) {
        if (world == null || start == null || rot == null) return null;
        double yawRad = Math.toRadians(rot.yaw);
        double pitchRad = Math.toRadians(rot.pitch);
        double cosPitch = Math.cos(pitchRad);
        double lookX = -Math.sin(yawRad) * cosPitch;
        double lookY = -Math.sin(pitchRad);
        double lookZ = Math.cos(yawRad) * cosPitch;
        // 关键 MC 1.7.10 修复：World.rayTraceBlocks 会原地修改传入的第一个 Vec3 参数！
        // 如果不复制 `start`，一旦首个偏移点被阻挡就会覆盖 `eye`，进而污染后续所有偏移点的射线检测！
        Vec3 startCopy = Vec3.createVectorHelper(start.xCoord, start.yCoord, start.zCoord);
        Vec3 end = Vec3.createVectorHelper(
                start.xCoord + lookX * reach,
                start.yCoord + lookY * reach,
                start.zCoord + lookZ * reach);
        return world.rayTraceBlocks(startCopy, end, stopOnLiquid);
    }

    /** 排好序的无遮挡视线（LOS）站位方案，用于首轮复合目标寻路及按序回退。 */
    public static final class VantagePlan {
        public final java.util.List<BlockPos3> primaryCompositeVantages;
        public final java.util.List<BlockPos3> allRankedVantages;

        public VantagePlan(java.util.List<BlockPos3> primaryCompositeVantages,
                           java.util.List<BlockPos3> allRankedVantages) {
            this.primaryCompositeVantages = primaryCompositeVantages;
            this.allRankedVantages = allRankedVantages;
        }
    }

    /**
     * 在 {@code target} 的原版触及范围内寻找最近的、眼部对 {@code target} 拥有无遮挡射线的可行走站位。
     * 解决布满管道/线缆的 GT 工厂中正交相邻格头顶有管道遮挡、而对角或台阶位却能干净触及机器的问题！
     */
    public static BlockPos3 findBestLineOfSightStandPos(Minecraft mc, BlockPos3 target) {
        return findBestLineOfSightStandPos(mc, target, false);
    }

    public static BlockPos3 findBestLineOfSightStandPos(Minecraft mc, BlockPos3 target, boolean excludeCurrentFeet) {
        java.util.List<BlockPos3> cands = findLineOfSightStandCandidates(mc, target, excludeCurrentFeet, null);
        return cands.isEmpty() ? null : cands.get(0);
    }

    /**
     * 针对要求必须命中特定朝向面（如向地下蓄水坑底 {@code UP} 面精准倒水）的操作，
     * 寻找对该指定面拥有真实无遮挡射线的最佳站位（FIX-025 / BUG-022）。
     */
    public static BlockPos3 findBestLineOfSightStandPosForSide(Minecraft mc,
                                                               BlockPos3 target,
                                                               ForgeDirection requiredSide,
                                                               boolean stopOnLiquid,
                                                               boolean excludeCurrentFeet) {
        return findBestLineOfSightStandPosForSide(mc, target, requiredSide, stopOnLiquid, excludeCurrentFeet, null);
    }

    /** 多格抽屉等交互必须从候选眼位命中指定子格，仅能看到同一面上的其他点还不够。 */
    public static BlockPos3 findBestLineOfSightStandPosForSide(Minecraft mc, BlockPos3 target,
            ForgeDirection requiredSide, boolean stopOnLiquid, boolean excludeCurrentFeet,
            java.util.function.Predicate<Vec3> exactHit) {
        if (requiredSide == null || requiredSide == ForgeDirection.UNKNOWN) {
            // 未限定目标朝向面且无需在液面停止射线时，直接复用通用最优视线站位搜索
            if (!stopOnLiquid) {
                return findBestLineOfSightStandPos(mc, target, excludeCurrentFeet);
            }
        }
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || target == null) return null;
        net.minecraft.world.World world = mc.theWorld;
        if (!world.blockExists(target.x, target.y, target.z)) return null;
        double rawReach = mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5D;
        // 预留 0.35 格走位停靠容差，防止角色停在方块非中心点时刚好超出服务端触及半径
        double reach = Math.max(3.3D, rawReach - 0.35D);
        BlockPos3 playerFeet = getPlayerFeet(mc.thePlayer);
        boolean useAir = NavigationEngine.get().canUseFlightVantages(mc);

        BlockPos3 bestPos = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                if (dx * dx + dz * dz > 16) continue;
                for (int dy = -5; dy <= 4; dy++) {
                    int sx = target.x + dx;
                    int sy = target.y + dy;
                    int sz = target.z + dz;
                    if (sy < 1 || sy > 253) continue;
                    if (excludeCurrentFeet && sx == playerFeet.x && sy == playerFeet.y && sz == playerFeet.z) continue;
                    // 排除目标方块自身所在柱体（脚部或头部与目标重合的非法站位）
                    if (sx == target.x && sz == target.z && (sy == target.y || sy + 1 == target.y)) continue;
                    boolean supported = isStandableTile(world, sx, sy, sz);
                    if (!supported && (!useAir || !isFlightVantage(world, sx, sy, sz))) continue;

                    double standFeetY = supported ? resolveStandSurfaceY(world, sx, sy, sz) : sy + FlightMotion.HEIGHT_OFFSET;
                    Vec3 eye = Vec3.createVectorHelper(sx + 0.5, standFeetY + 1.62, sz + 0.5);
                    // 验证从该候选站位眼部出发能否无遮挡且不误碰途经液体地直接命中 requiredSide
                    if (exactHit != null ? !exactHit.test(eye)
                            : findReachableBlockSideHitFrom(world, eye, target, reach, requiredSide, stopOnLiquid) == null) {
                        continue;
                    }

                    // 统计四向可通行出口数，惩罚死胡同或 1x1 坑底站位
                    int exits = 0;
                    int[][] card = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                    for (int[] c : card) {
                        int nx = sx + c[0], nz = sz + c[1];
                        if (useAir && isFlightVantage(world, nx, sy, nz)
                                || isStandableTile(world, nx, sy, nz)
                                || isStandableTile(world, nx, sy - 1, nz)
                                || isStandableTile(world, nx, sy + 1, nz)) {
                            exits++;
                        }
                    }
                    BlockPos3 candPos = new BlockPos3(sx, sy, sz);
                    // 将目标朝向面的水平法向量作为正面偏好传入评分器，优先选择正对目标面的站位
                    int prefX = (requiredSide != null && requiredSide != ForgeDirection.UNKNOWN) ? requiredSide.offsetX : 0;
                    int prefZ = (requiredSide != null && requiredSide != ForgeDirection.UNKNOWN) ? requiredSide.offsetZ : 0;
                    boolean hasHorizFace = prefX != 0 || prefZ != 0;
                    double score = MobilityMath.scoreVantageCandidate(
                            candPos, target, playerFeet, exits, prefX, prefZ, hasHorizFace, null, false);
                    score += MobilityMath.flightVantageAdjustment(candPos, target, playerFeet, supported,
                            RtsConfig.movementStrategy == com.gtnhrts.navigation.MovementStrategy.FLIGHT);
                    if (score < bestScore) {
                        bestScore = score;
                        bestPos = candPos;
                    }
                }
            }
        }
        return bestPos;
    }

    public static java.util.List<BlockPos3> findLineOfSightStandCandidates(Minecraft mc, BlockPos3 target, boolean excludeCurrentFeet) {
        return findLineOfSightStandCandidates(mc, target, excludeCurrentFeet, null);
    }

    public static java.util.List<BlockPos3> findLineOfSightStandCandidates(Minecraft mc,
                                                                           BlockPos3 target,
                                                                           boolean excludeCurrentFeet,
                                                                           BlockPos3 nextTargetHint) {
        return computeLineOfSightVantagePlan(mc, target, excludeCurrentFeet, nextTargetHint).allRankedVantages;
    }

    public static double vantageReach(Minecraft mc) {
        double rawReach = mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5D;
        return Math.max(3.3D, rawReach - 0.45D);
    }

    /**
     * 计算 {@code target} 周围 {@code reach - 0.45} 范围内的无遮挡视线候选站位，
     * 并大幅奖励无需走动即可同时触及 {@code nextTargetHint} 的共享视线“甜点”格！
     */
    public static VantagePlan computeLineOfSightVantagePlan(Minecraft mc,
                                                            BlockPos3 target,
                                                            boolean excludeCurrentFeet,
                                                            BlockPos3 nextTargetHint) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || target == null) {
            return new VantagePlan(java.util.Collections.emptyList(), java.util.Collections.emptyList());
        }
        net.minecraft.world.World world = mc.theWorld;
        if (!world.blockExists(target.x, target.y, target.z)) {
            return new VantagePlan(java.util.Collections.emptyList(), java.util.Collections.emptyList());
        }
        return vantagePlan(mc, target, excludeCurrentFeet, nextTargetHint, vantageReach(mc));
    }

    /** From a nearby stop, include the last fraction of reach reserved for motion.
     * The actual interaction still uses a fresh ray from the player's eyes. */
    public static java.util.List<BlockPos3> fullReachVantages(Minecraft mc, BlockPos3 target, BlockPos3 hint) {
        if (!mc.theWorld.blockExists(target.x, target.y, target.z)) return java.util.List.of();
        double reach = mc.playerController == null ? 4.5 : mc.playerController.getBlockReachDistance();
        return vantagePlan(mc, target, true, hint, reach).allRankedVantages;
    }

    private static VantagePlan vantagePlan(Minecraft mc, BlockPos3 target, boolean excludeCurrentFeet,
                                           BlockPos3 nextTargetHint, double reach) {
        net.minecraft.world.World world = mc.theWorld;
        BlockPos3 playerFeet = getPlayerFeet(mc.thePlayer);
        boolean useAir = NavigationEngine.get().canUseFlightVantages(mc);
        ForgeDirection termFace = null;
        try {
            termFace = UnifiedStorageBridge.findTerminalPartDirection(
                    world.getTileEntity(target.x, target.y, target.z));
        } catch (Throwable ignored) {}
        boolean nextHintLoaded = nextTargetHint != null
                && !nextTargetHint.equals(target)
                && world.blockExists(nextTargetHint.x, nextTargetHint.y, nextTargetHint.z);

        java.util.List<Object[]> scored = new java.util.ArrayList<>();
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                if (dx * dx + dz * dz > 16) continue;
                for (int dy = -5; dy <= 2; dy++) {
                    int sx = target.x + dx;
                    int sy = target.y + dy;
                    int sz = target.z + dz;
                    if (sy < 1 || sy > 253) continue;
                    if (excludeCurrentFeet && sx == playerFeet.x && sy == playerFeet.y && sz == playerFeet.z) continue;
                    if (sx == target.x && sz == target.z && (sy == target.y || sy + 1 == target.y)) continue;
                    boolean supported = isStandableTile(world, sx, sy, sz);
                    if (!supported && (!useAir || !isFlightVantage(world, sx, sy, sz))) continue;

                    double standFeetY = supported ? resolveStandSurfaceY(world, sx, sy, sz) : sy + FlightMotion.HEIGHT_OFFSET;
                    Vec3 eye = Vec3.createVectorHelper(sx + 0.5, standFeetY + 1.62, sz + 0.5);
                    if (findReachableBlockHitFrom(world, eye, target, reach) == null) continue;

                    // 统计同高度可通行出口数，避免选到孤立机器顶面或 1x1 深坑
                    int exits = 0;
                    int[][] card = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                    for (int[] c : card) {
                        int nx = sx + c[0], nz = sz + c[1];
                        if (useAir && isFlightVantage(world, nx, sy, nz)
                                || isStandableTile(world, nx, sy, nz)
                                || isStandableTile(world, nx, sy - 1, nz)
                                || isStandableTile(world, nx, sy + 1, nz)) {
                            exits++;
                        }
                    }

                    BlockPos3 candPos = new BlockPos3(sx, sy, sz);
                    boolean sharedLosToNext = false;
                    if (nextHintLoaded && candPos.distSq(nextTargetHint) <= 25.0D) {
                        sharedLosToNext = findReachableBlockHitFrom(world, eye, nextTargetHint, reach) != null;
                    }

                    double score = MobilityMath.scoreVantageCandidate(
                            candPos,
                            target,
                            playerFeet,
                            exits,
                            termFace != null ? termFace.offsetX : 0,
                            termFace != null ? termFace.offsetZ : 0,
                            termFace != null,
                            nextTargetHint,
                            sharedLosToNext
                    );
                    score += MobilityMath.flightVantageAdjustment(candPos, target, playerFeet, supported,
                            RtsConfig.movementStrategy == com.gtnhrts.navigation.MovementStrategy.FLIGHT);
                    scored.add(new Object[]{score, candPos});
                }
            }
        }
        scored.sort(java.util.Comparator.comparingDouble(a -> (Double) a[0]));
        // 排序前已经对每一格做过射线检查。不要让前十个同层站位挤掉另一层唯一可达的站位。
        int limit = scored.size();
        java.util.List<BlockPos3> sortedPositions = new java.util.ArrayList<>(limit);
        java.util.List<Double> sortedScores = new java.util.ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            sortedScores.add((Double) scored.get(i)[0]);
            sortedPositions.add((BlockPos3) scored.get(i)[1]);
        }
        java.util.List<BlockPos3> primary = MobilityMath.selectPrimaryCompositeVantages(
                sortedPositions, sortedScores, 8);
        return new VantagePlan(primary, sortedPositions);
    }

    public static double resolveStandSurfaceY(net.minecraft.world.World world, int x, int y, int z) {
        try {
            net.minecraft.block.Block floor = world.getBlock(x, y - 1, z);
            if (floor != null) {
                floor.setBlockBoundsBasedOnState(world, x, y - 1, z);
                double top = floor.getBlockBoundsMaxY();
                if (top >= 0.45D && top <= 1.05D) {
                    return (y - 1) + top;
                }
            }
        } catch (Throwable ignored) {}
        return y;
    }

    /** 仅用于可飞行的交互候选。不得把无底板的格子当作步行、种田或游泳的着陆点。 */
    public static boolean isFlightVantage(net.minecraft.world.World world, int x, int y, int z) {
        return safeFlightFloor(world, x, y, z) && world.isAirBlock(x, y, z) && world.isAirBlock(x, y + 1, z);
    }

    public static boolean safeFlightFloor(net.minecraft.world.World world, int x, int y, int z) {
        if (world == null || y < 1 || y > 253 || !world.blockExists(x, y, z)
                || !NavigationEngine.get().permitsFlight(x,y,z)) return false;
        var floor = world.getBlock(x, y - 1, z);
        if (isDangerousStandBlock(floor) || floor instanceof net.minecraft.block.BlockFence
                || floor instanceof net.minecraft.block.BlockWall || floor instanceof net.minecraft.block.BlockFenceGate)
            return false;
        AxisAlignedBB box = floor == null ? null : floor.getCollisionBoundingBoxFromPool(world, x, y - 1, z);
        return box == null || box.maxY <= y;
    }

    public static boolean isStandableTile(net.minecraft.world.World world, int x, int y, int z) {
        if (world == null || y < 1 || y > 253 || !world.blockExists(x, y, z)) return false;
        net.minecraft.block.Block floor = world.getBlock(x, y - 1, z);
        if (floor == null || floor == net.minecraft.init.Blocks.air) return false;
        if (com.gtnhrts.navigation.world.MinecraftWorldView.etherealGlass(floor)
                && world.getBlockMetadata(x, y - 1, z) < 3) return false;
        if (isDangerousStandBlock(floor)) return false;
        if (floor instanceof net.minecraft.block.BlockFence
                || floor instanceof net.minecraft.block.BlockWall
                || floor instanceof net.minecraft.block.BlockFenceGate) {
            return false;
        }
        net.minecraft.block.material.Material floorMat = floor.getMaterial();
        if (floorMat == null
                || floorMat == net.minecraft.block.material.Material.air
                || floorMat == net.minecraft.block.material.Material.water
                || floorMat == net.minecraft.block.material.Material.lava
                || floorMat == net.minecraft.block.material.Material.fire
                || floorMat == net.minecraft.block.material.Material.portal) {
            return false;
        }
        try {
            floor.setBlockBoundsBasedOnState(world, x, y - 1, z);
            if (floor.getBlockBoundsMaxY() > 1.05D) {
                return false;
            }
        } catch (Throwable ignored) {}
        if (!(floor instanceof net.minecraft.block.BlockSlab)
                && !(floor instanceof net.minecraft.block.BlockStairs)
                && !floorMat.blocksMovement()) {
            return false;
        }
        return isPassableStandSpace(world, x, y, z) && isPassableStandSpace(world, x, y + 1, z);
    }

    public static boolean isPassableStandSpace(net.minecraft.world.World world, int x, int y, int z) {
        net.minecraft.block.Block b = world.getBlock(x, y, z);
        if (b == null || b == net.minecraft.init.Blocks.air) return true;
        if (isDangerousStandBlock(b)) return false;
        if (b instanceof net.minecraft.block.BlockFence
                || b instanceof net.minecraft.block.BlockWall
                || b instanceof net.minecraft.block.BlockFenceGate) {
            return false;
        }
        net.minecraft.block.material.Material mat = b.getMaterial();
        if (mat == net.minecraft.block.material.Material.carpet || b == net.minecraft.init.Blocks.snow_layer) {
            return world.getBlockMetadata(x, y, z) <= 2;
        }
        if (mat != null && mat.blocksMovement()) {
            return false;
        }
        try {
            int meta = world.getBlockMetadata(x, y, z);
            if (b.hasTileEntity(meta) && b.getCollisionBoundingBoxFromPool(world, x, y, z) != null) {
                return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
        return true;
    }

    public static boolean isDangerousStandBlock(net.minecraft.block.Block b) {
        if (b == null) return false;
        net.minecraft.block.material.Material m = b.getMaterial();
        return m == net.minecraft.block.material.Material.lava
                || m == net.minecraft.block.material.Material.fire
                || m == net.minecraft.block.material.Material.portal
                || b == net.minecraft.init.Blocks.cactus
                || b == net.minecraft.init.Blocks.web
                || b == net.minecraft.init.Blocks.fire
                || b == net.minecraft.init.Blocks.portal
                || b == net.minecraft.init.Blocks.end_portal;
    }

    /** 纯逻辑可测试辅助方法（Bug #90）：检查眼部位置与命中点是否准确落在 AE2 CableBus 的终端面板表面上。 */
    public static boolean isValidAe2TerminalPanelHit(double eyeX, double eyeY, double eyeZ,
                                                     int bx, int by, int bz,
                                                     double hitX, double hitY, double hitZ,
                                                     int sideHit, ForgeDirection termFace) {
        if (termFace == null) return true;
        return ProjectionMath.isValidAe2TerminalPanelHit(
                eyeX, eyeY, eyeZ, bx, by, bz, hitX, hitY, hitZ,
                sideHit, termFace.offsetX, termFace.offsetY, termFace.offsetZ, termFace.ordinal());
    }

    /**
     * 在真实玩家触及距离内，为目标方块寻找可达的瞄准旋转角与射线命中结果。
     */
    public static AimHit findReachableBlockHit(Minecraft mc, BlockPos3 target) {
        return findReachableBlockHit(mc, target, false);
    }

    public static AimHit findReachableBlockHit(Minecraft mc, BlockPos3 target, boolean stopOnLiquid) {
        EntityPlayerSP player = mc.thePlayer;
        if (player == null || mc.theWorld == null) return null;
        double reach = mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5;
        return findReachableBlockHitFrom(mc.theWorld, getEyePosition(player), target, reach, stopOnLiquid);
    }

    /**
     * 在真实玩家触及距离内，为目标方块的指定朝向面寻找无遮挡射线命中结果（FIX-025 / BUG-022）。
     * 当 {@code requiredSide} 为 {@code null} 或 {@code UNKNOWN} 时退化为任意可见面命中。
     */
    public static AimHit findReachableBlockSideHit(Minecraft mc,
                                                   BlockPos3 target,
                                                   ForgeDirection requiredSide,
                                                   boolean stopOnLiquid) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return null;
        double reach = mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5;
        return findReachableBlockSideHitFrom(
                mc.theWorld, getEyePosition(mc.thePlayer), target, reach, requiredSide, stopOnLiquid);
    }

    /**
     * 从给定眼部坐标 {@code eye} 出发，在目标方块 {@code target} 的指定朝向面 {@code requiredSide} 上
     * 按 13 点 UV 采样网格（中心 + 十字轴 + 四角，法向向内缩进 0.02 避免浮点跨面越界）执行真实射线检测，
     * 仅接受严格落在该目标方块且 {@code sideHit == requiredSide.ordinal()} 的命中结果。
     */
    public static AimHit findReachableBlockSideHitFrom(net.minecraft.world.World world,
                                                       Vec3 eye,
                                                       BlockPos3 target,
                                                       double reach,
                                                       ForgeDirection requiredSide,
                                                       boolean stopOnLiquid) {
        if (world == null || eye == null || target == null) return null;
        if (requiredSide == null || requiredSide == ForgeDirection.UNKNOWN) {
            return findReachableBlockHitFrom(world, eye, target, reach, stopOnLiquid);
        }
        int wantSide = requiredSide.ordinal();
        double[][] uvGrid = {
                {0.50, 0.50},
                {0.20, 0.50},
                {0.80, 0.50},
                {0.50, 0.20},
                {0.50, 0.80},
                {0.88, 0.50},
                {0.12, 0.50},
                {0.50, 0.88},
                {0.50, 0.12},
                {0.85, 0.85},
                {0.15, 0.15},
                {0.85, 0.15},
                {0.15, 0.85}
        };
        for (double[] uv : uvGrid) {
            double ox, oy, oz;
            switch (requiredSide) {
                case DOWN:
                    ox = uv[0]; oy = 0.02; oz = uv[1];
                    break;
                case UP:
                    ox = uv[0]; oy = 0.98; oz = uv[1];
                    break;
                case NORTH:
                    ox = uv[0]; oy = uv[1]; oz = 0.02;
                    break;
                case SOUTH:
                    ox = uv[0]; oy = uv[1]; oz = 0.98;
                    break;
                case WEST:
                    ox = 0.02; oy = uv[1]; oz = uv[0];
                    break;
                case EAST:
                    ox = 0.98; oy = uv[1]; oz = uv[0];
                    break;
                default:
                    ox = 0.50; oy = 0.50; oz = 0.50;
                    break;
            }
            double tx = target.x + ox;
            double ty = target.y + oy;
            double tz = target.z + oz;
            double dx = tx - eye.xCoord;
            double dy = ty - eye.yCoord;
            double dz = tz - eye.zCoord;
            if (dx * dx + dy * dy + dz * dz > reach * reach) continue;
            Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, tx, ty, tz);
            MovingObjectPosition hit = rayTraceFromEye(world, eye, rot, reach, stopOnLiquid);
            if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                    && hit.blockX == target.x && hit.blockY == target.y && hit.blockZ == target.z
                    && hit.sideHit == wantSide) {
                return new AimHit(rot, hit);
            }
        }
        return null;
    }

    public static AimHit findReachableBlockHitFrom(net.minecraft.world.World world, Vec3 eye, BlockPos3 target, double reach) {
        return findReachableBlockHitFrom(world, eye, target, reach, false);
    }

    public static AimHit findReachableBlockHitFrom(net.minecraft.world.World world, Vec3 eye, BlockPos3 target,
                                                   double reach, boolean stopOnLiquid) {
        if (world == null || eye == null || target == null) return null;

        // Bug #90：对于特定面上装有终端/合成终端的 AE2 TileCableBus，
        // 仅瞄准并接受直接落在该终端面板面上的命中（绝不点击正中央的玻璃线缆！）。
        ForgeDirection termFace = null;
        try {
            termFace = UnifiedStorageBridge.findTerminalPartDirection(
                    world.getTileEntity(target.x, target.y, target.z));
        } catch (Throwable ignored) {}
        if (termFace != null) {
            double nx = termFace.offsetX, ny = termFace.offsetY, nz = termFace.offsetZ;
            double eyeDot = (eye.xCoord - (target.x + 0.5)) * nx
                    + (eye.yCoord - (target.y + 0.5)) * ny
                    + (eye.zCoord - (target.z + 0.5)) * nz;
            if (eyeDot <= 0.25) {
                return null;
            }
            // 直接在薄终端屏幕表面构造瞄准点（距面板边缘向内缩进 0.06..0.12）
            double cx = 0.5 + nx * 0.44;
            double cy = 0.5 + ny * 0.44;
            double cz = 0.5 + nz * 0.44;
            double[][] panelOffsets = {
                    {cx, cy, cz},
                    {cx + (nx == 0 ? 0.14 : 0), cy + (ny == 0 ? 0.14 : 0), cz + (nz == 0 ? 0.14 : 0)},
                    {cx - (nx == 0 ? 0.14 : 0), cy - (ny == 0 ? 0.14 : 0), cz - (nz == 0 ? 0.14 : 0)},
                    {0.5 + nx * 0.38, 0.5 + ny * 0.38, 0.5 + nz * 0.38},
                    {0.5 + nx * 0.48, 0.40 + ny * 0.48, 0.5 + nz * 0.48}
            };
            for (double[] off : panelOffsets) {
                double tx = target.x + off[0];
                double ty = target.y + off[1];
                double tz = target.z + off[2];
                double dx = tx - eye.xCoord, dy = ty - eye.yCoord, dz = tz - eye.zCoord;
                if (dx * dx + dy * dy + dz * dz > reach * reach) continue;
                Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, tx, ty, tz);
                MovingObjectPosition hit = rayTraceFromEye(world, eye, rot, reach);
                if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                        && hit.blockX == target.x && hit.blockY == target.y && hit.blockZ == target.z
                        && hit.hitVec != null
                        && isValidAe2TerminalPanelHit(eye.xCoord, eye.yCoord, eye.zCoord,
                                target.x, target.y, target.z,
                                hit.hitVec.xCoord, hit.hitVec.yCoord, hit.hitVec.zCoord,
                                hit.sideHit, termFace)) {
                    return new AimHit(rot, hit);
                }
            }
            return null;
        }

        // 首先直接瞄准方块精确的动态碰撞箱中心（对浇注龙头等小型方块至关重要！）
        double cx = 0.5, cy = 0.45, cz = 0.5;
        try {
            net.minecraft.block.Block b = world.getBlock(target.x, target.y, target.z);
            if (b != null) {
                b.setBlockBoundsBasedOnState(world, target.x, target.y, target.z);
                cx = 0.5 * (b.getBlockBoundsMinX() + b.getBlockBoundsMaxX());
                cy = 0.5 * (b.getBlockBoundsMinY() + b.getBlockBoundsMaxY());
                cz = 0.5 * (b.getBlockBoundsMinZ() + b.getBlockBoundsMaxZ());
            }
        } catch (Throwable ignored) {}

        // 候选瞄准点顺序：动态碰撞箱中心、暴露的外表面点（向内缩进 0.02/0.98，使得紧贴 y+1 处头顶 GT 巨型流体管道下方站立时
        // 也能干净命中机器正面而不会蹭到上方管道！），
        // 最后是内部/边角回退点（兼容箱子 [0.0625..0.9375, 0..0.875] 及非完整方块）。
        double[][] offsets = stopOnLiquid ? new double[][]{
                {0.5, 0.85, 0.5},
                {0.5, 0.5, 0.5},
                {0.25, 0.85, 0.5},
                {0.75, 0.85, 0.5},
                {0.5, 0.85, 0.25},
                {0.5, 0.85, 0.75}
        } : new double[][]{
                {cx, cy, cz},
                // 在北/南/西/东四个水平侧面除中轴点外补充四角采样点（0.15/0.85），
                // 确保正面中央被管道、线缆或紧邻方块局部遮挡时仍能从可见边角命中目标方块
                {0.5, 0.35, 0.02},
                {0.5, 0.65, 0.02},
                {0.15, 0.85, 0.02},
                {0.85, 0.85, 0.02},
                {0.15, 0.15, 0.02},
                {0.85, 0.15, 0.02},
                {0.5, 0.35, 0.98},
                {0.5, 0.65, 0.98},
                {0.15, 0.85, 0.98},
                {0.85, 0.85, 0.98},
                {0.15, 0.15, 0.98},
                {0.85, 0.15, 0.98},
                {0.02, 0.35, 0.5},
                {0.02, 0.65, 0.5},
                {0.02, 0.85, 0.15},
                {0.02, 0.85, 0.85},
                {0.02, 0.15, 0.15},
                {0.02, 0.15, 0.85},
                {0.98, 0.35, 0.5},
                {0.98, 0.65, 0.5},
                {0.98, 0.85, 0.15},
                {0.98, 0.85, 0.85},
                {0.98, 0.15, 0.15},
                {0.98, 0.15, 0.85},
                {0.5, 0.98, 0.5},
                {0.12, 0.98, 0.5},
                {0.88, 0.98, 0.5},
                {0.5, 0.98, 0.12},
                {0.5, 0.98, 0.88},
                {0.15, 0.98, 0.15},
                {0.85, 0.98, 0.85},
                {0.15, 0.98, 0.85},
                {0.85, 0.98, 0.15},
                {0.5, 0.02, 0.5},
                {0.5, 0.45, 0.5},
                {0.5, 0.85, 0.5},
                {0.5, 0.12, 0.5},
                {0.5, 0.45, 0.12},
                {0.5, 0.45, 0.88},
                {0.12, 0.45, 0.5},
                {0.88, 0.45, 0.5},
                {0.25, 0.7, 0.25},
                {0.75, 0.7, 0.75}
        };

        for (double[] off : offsets) {
            double tx = target.x + off[0];
            double ty = target.y + off[1];
            double tz = target.z + off[2];
            double dx = tx - eye.xCoord;
            double dy = ty - eye.yCoord;
            double dz = tz - eye.zCoord;
            if (dx * dx + dy * dy + dz * dz > reach * reach) {
                continue;
            }
            Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, tx, ty, tz);
            MovingObjectPosition hit = rayTraceFromEye(world, eye, rot, reach, stopOnLiquid);
            if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                    && hit.blockX == target.x && hit.blockY == target.y && hit.blockZ == target.z) {
                return new AimHit(rot, hit);
            }
        }
        return null;
    }

    public static final class AimHit {
        public final Rotation rotation;
        public final MovingObjectPosition hit;

        public AimHit(Rotation rotation, MovingObjectPosition hit) {
            this.rotation = rotation;
            this.hit = hit;
        }
    }

    public void tick(Minecraft mc, boolean keepControl) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            NavigationInputBridge.setActive(false);
            return;
        }

        if (rightClickCooldown > 0) {
            rightClickCooldown--;
        }

        boolean hasMoveKey = isForced(Input.MOVE_FORWARD) || isForced(Input.MOVE_BACK)
                || isForced(Input.MOVE_LEFT) || isForced(Input.MOVE_RIGHT)
                || isForced(Input.JUMP) || isForced(Input.SNEAK);
        // 统一委托 shouldStayActive 判定：当 MineBlockAction 在后台/锁视角直控挖掘模式下置位 breakingBlock 时，
        // 即使未强制按住 CLICK_LEFT 也必须维持激活态，防止原版 func_147115_a(false) 每 tick 清零挖掘进度
        boolean active = NavigationInputBridge.shouldStayActive(
                keepControl,
                hasMoveKey,
                isForced(Input.CLICK_LEFT),
                isForced(Input.CLICK_RIGHT),
                NavigationInputBridge.isBreakingBlock());
        NavigationInputBridge.setActive(active);

        if (active) {
            if (mc.gameSettings != null) {
                NavigationInputBridge.registerMovementKeyBindings(
                        mc.gameSettings.keyBindJump,
                        mc.gameSettings.keyBindSneak,
                        mc.gameSettings.keyBindForward,
                        mc.gameSettings.keyBindBack,
                        mc.gameSettings.keyBindLeft,
                        mc.gameSettings.keyBindRight,
                        mc.gameSettings.keyBindSprint
                );
                if (!boostKeyResolved) {
                    boostKeyResolved = true;
                    cachedBoostKey = findIc2BoostKeyBinding(mc.gameSettings);
                }
                NavigationInputBridge.registerBoostKeyBinding(cachedBoostKey);
            }
            if (!(mc.thePlayer.movementInput instanceof BotMovementInput)) {
                mc.thePlayer.movementInput = new BotMovementInput(this, mc.thePlayer.movementInput);
            }
            BotMovementInput bot = (BotMovementInput) mc.thePlayer.movementInput;
            // 有的装备在 PlayerTick.START 就按上一刻 moveForward 的正负追加整次推力。
            // 松键、换向或短按微调时先释放旧轴，实际位移和速度始终交给游戏计算。
            if (moveThrottle < 1 || !isForced(mc.thePlayer.moveForward > 0 ? Input.MOVE_FORWARD : Input.MOVE_BACK))
                mc.thePlayer.moveForward = 0;
            if (!isForced(mc.thePlayer.moveStrafing > 0 ? Input.MOVE_LEFT : Input.MOVE_RIGHT))
                mc.thePlayer.moveStrafing = 0;
            if (smoothWalkMode && lookTarget != null) NavigationInputBridge.setOverrideMoveYaw(lookTarget.yaw);
            boolean sprintForced = publishMovementKeys(isForced(Input.SPRINT)
                    && !mc.thePlayer.isCollidedHorizontally && !mc.thePlayer.isUsingItem()
                    && !mc.thePlayer.isPotionActive(net.minecraft.potion.Potion.blindness)
                    && (mc.thePlayer.capabilities.allowFlying || mc.thePlayer.getFoodStats().getFoodLevel() > 6));
            // 在第 1 tick 立即进入原版疾跑状态，无需等待双击或边沿触发
            if (!sprintForced) {
                bot.releaseSprint(mc.thePlayer);
            } else if (!mc.thePlayer.isSprinting()) {
                mc.thePlayer.setSprinting(true);
                bot.startedSprint = true;
            }
        } else {
            NavigationInputBridge.clearForcedKeys();
            restoreMovement(mc.thePlayer);
        }

        // 使用玩家的真实瞄准方向执行左键挖掘或右键交互
        if (isForced(Input.CLICK_LEFT)) {
            setInput(Input.CLICK_RIGHT, false);
            tickBreak(mc);
        } else if (didBreakLastTick) {
            stopBreaking(mc);
        }

        if (isForced(Input.CLICK_RIGHT) && rightClickCooldown <= 0) {
            tickRightClick(mc);
        }
    }

    public boolean rightClickBlockNow(Minecraft mc, AimHit aimHit) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || aimHit == null) return false;
        EntityPlayerSP player = mc.thePlayer;
        faceInteraction(player, aimHit.rotation);
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                    aimHit.rotation.yaw, aimHit.rotation.pitch, player.onGround));
        }
        ItemStack held = player.getCurrentEquippedItem();
        MovingObjectPosition hit = aimHit.hit;
        boolean ok = mc.playerController.onPlayerRightClick(
                player, mc.theWorld, held,
                hit.blockX, hit.blockY, hit.blockZ,
                hit.sideHit, hit.hitVec);
        if (ok) {
            player.swingItem();
            rightClickCooldown = 4;
            TaskManager.get().notifyStorageRightClicked(
                    new BlockPos3(hit.blockX, hit.blockY, hit.blockZ));
        }
        return ok;
    }

    private void tickBreak(Minecraft mc) {
        Rotation rot = effectiveRotation(mc.thePlayer);
        double reach = mc.playerController.getBlockReachDistance();
        MovingObjectPosition trace = rayTraceFromPlayer(mc, rot, reach);
        if (trace == null || trace.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            stopBreaking(mc);
            return;
        }
        if (expectedBreakTarget != null && (trace.blockX != expectedBreakTarget.x
                || trace.blockY != expectedBreakTarget.y || trace.blockZ != expectedBreakTarget.z)) {
            stopBreaking(mc);
            return;
        }
        MixinPlayerControllerMP accessor = (MixinPlayerControllerMP) mc.playerController;
        NavigationInputBridge.setBreakingBlock(true);
        boolean sameBlock = didBreakLastTick
                && trace.blockX == breakingX && trace.blockY == breakingY && trace.blockZ == breakingZ
                && accessor.gtnhrts$isHittingBlock();
        if (!sameBlock) {
            accessor.gtnhrts$syncCurrentPlayItem();
            mc.playerController.clickBlock(trace.blockX, trace.blockY, trace.blockZ, trace.sideHit);
            mc.thePlayer.swingItem();
            breakingX = trace.blockX;
            breakingY = trace.blockY;
            breakingZ = trace.blockZ;
        } else {
            net.minecraft.block.Block beforeBlock = mc.theWorld.getBlock(trace.blockX, trace.blockY, trace.blockZ);
            int beforeMeta = mc.theWorld.getBlockMetadata(trace.blockX, trace.blockY, trace.blockZ);
            mc.playerController.onPlayerDamageBlock(trace.blockX, trace.blockY, trace.blockZ, trace.sideHit);
            mc.thePlayer.swingItem();
            if (beforeBlock != null && !beforeBlock.isAir(mc.theWorld, trace.blockX, trace.blockY, trace.blockZ)
                    && mc.theWorld.isAirBlock(trace.blockX, trace.blockY, trace.blockZ)) {
                try {
                    com.gtnhrts.building.topdown.client.rendering.animation.PlacementAnimationRenderer.addDestroy(
                            new com.gtnhrts.building.topdown.platform.math.BlockPos(trace.blockX, trace.blockY, trace.blockZ),
                            com.gtnhrts.building.topdown.platform.block.BlockState.of(beforeBlock, beforeMeta));
                } catch (Throwable ignored) {}
            }
        }
        didBreakLastTick = true;
    }

    private void stopBreaking(Minecraft mc) {
        NavigationInputBridge.setBreakingBlock(false);
        if (didBreakLastTick && mc != null && mc.playerController != null) {
            mc.playerController.resetBlockRemoving();
            didBreakLastTick = false;
            breakingX = Integer.MIN_VALUE;
            breakingY = Integer.MIN_VALUE;
            breakingZ = Integer.MIN_VALUE;
        }
    }

    private void tickRightClick(Minecraft mc) {
        Rotation rot = effectiveRotation(mc.thePlayer);
        double reach = mc.playerController.getBlockReachDistance();
        MovingObjectPosition trace = rayTraceFromPlayer(mc, rot, reach);
        if (trace == null || trace.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            return;
        }
        faceInteraction(mc.thePlayer, rot);
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                    rot.yaw, rot.pitch, mc.thePlayer.onGround));
        }
        ItemStack held = mc.thePlayer.getCurrentEquippedItem();
        if (mc.playerController.onPlayerRightClick(
                mc.thePlayer, mc.theWorld, held,
                trace.blockX, trace.blockY, trace.blockZ,
                trace.sideHit, trace.hitVec)) {
            mc.thePlayer.swingItem();
            rightClickCooldown = 4;
        }
    }

    public Rotation effectiveRotation(EntityPlayerSP player) {
        if (lookTarget != null) {
            return lookTarget;
        }
        return new Rotation(player.rotationYaw, player.rotationPitch);
    }

    private void onPrePlayerUpdate() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || lookTarget == null) {
            NavigationInputBridge.setOverrideMoveYaw(null);
            return;
        }
        EntityPlayerSP player = mc.thePlayer;
        if (keepsPlayerView()) {
            NavigationInputBridge.setOverrideMoveYaw(lookTarget.yaw);
            return;
        }
        if (silentLook && RtsConfig.freeLook) {
            savedRotation = new Rotation(player.rotationYaw, player.rotationPitch);
            player.rotationYaw = MobilityMath.unwrapYawRelativeTo(
                    player.prevRotationYaw, lookTarget.yaw);
            player.rotationPitch = lookTarget.pitch;
            NavigationInputBridge.setOverrideMoveYaw(lookTarget.yaw);
        } else if (smoothWalkMode && !isForced(Input.CLICK_LEFT) && !isForced(Input.CLICK_RIGHT)) {
            savedRotation = null;
            Rotation vis = visualWalkTarget != null ? visualWalkTarget : lookTarget;
            player.rotationYaw = MobilityMath.smoothWalkAngleStep(
                    player.prevRotationYaw, vis.yaw, 0.24F, 13.5F, 0.65F);
            float pitchDiff = vis.pitch - player.prevRotationPitch;
            if (Math.abs(pitchDiff) <= 0.45F) {
                player.rotationPitch = player.prevRotationPitch;
            } else {
                float pStep = Math.max(-5.5F, Math.min(5.5F, pitchDiff * 0.20F));
                player.rotationPitch = Math.max(-90.0F, Math.min(90.0F, player.prevRotationPitch + pStep));
            }
            // 精确的移动与跳跃物理计算始终严格跟随当前路径段的精确朝向！
            NavigationInputBridge.setOverrideMoveYaw(lookTarget.yaw);
        } else {
            savedRotation = null;
            player.rotationYaw = MobilityMath.unwrapYawRelativeTo(
                    player.prevRotationYaw, lookTarget.yaw);
            player.rotationPitch = lookTarget.pitch;
            NavigationInputBridge.setOverrideMoveYaw(lookTarget.yaw);
        }
    }

    private void onPostPlayerUpdate() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer != null && savedRotation != null) {
            mc.thePlayer.rotationYaw = savedRotation.yaw;
            mc.thePlayer.rotationPitch = savedRotation.pitch;
            savedRotation = null;
        }
    }

    private static Object findIc2BoostKeyBinding(net.minecraft.client.settings.GameSettings gs) {
        if (gs == null || gs.keyBindings == null) return null;
        for (net.minecraft.client.settings.KeyBinding kb : gs.keyBindings) {
            if (kb != null && "IC2".equalsIgnoreCase(kb.getKeyCategory())
                    && "Boost Key".equalsIgnoreCase(kb.getKeyDescription())) return kb;
        }
        return null;
    }

    boolean publishMovementKeys(boolean eligible) {
        boolean sprint = eligible && RtsConfig.allowSprint && isForced(Input.SPRINT)
                && isForced(Input.MOVE_FORWARD) && !isForced(Input.SNEAK);
        // 跳跃时禁止加速，避免量子靴触发高跳。
        NavigationInputBridge.setForcedMovementKeys(
                isForced(Input.JUMP), isForced(Input.SNEAK),
                isForced(Input.MOVE_FORWARD), isForced(Input.MOVE_BACK),
                isForced(Input.MOVE_LEFT), isForced(Input.MOVE_RIGHT),
                sprint, sprint && !isForced(Input.JUMP));
        return sprint;
    }

    static final class BotMovementInput extends MovementInput {
        private final InputOverrideHandler handler;

        private final MovementInput previous;
        private boolean startedSprint;

        BotMovementInput(InputOverrideHandler handler, MovementInput previous) {
            this.previous = previous;
            this.handler = handler;
        }

        void releaseSprint(EntityPlayerSP player) {
            if (startedSprint && player.isSprinting()) player.setSprinting(false);
            startedSprint = false;
        }

        @Override
        public void updatePlayerMoveState() {
            this.moveStrafe = 0.0F;
            this.moveForward = 0.0F;
            this.jump = handler.isForced(Input.JUMP);
            this.sneak = handler.isForced(Input.SNEAK);

            // 原版快速两次前进也能开启疾跑。步行任务把前进量保持在 0.8 触发线以下。
            if (handler.isForced(Input.MOVE_FORWARD)) this.moveForward += handler.walkOnly ? 0.79F : 1.0F;
            if (handler.isForced(Input.MOVE_BACK)) this.moveForward -= 1.0F;
            this.moveForward *= handler.moveThrottle;
            if (handler.isForced(Input.MOVE_LEFT)) this.moveStrafe += 1.0F;
            if (handler.isForced(Input.MOVE_RIGHT)) this.moveStrafe -= 1.0F;

            if (this.sneak) {
                this.moveStrafe *= 0.3F;
                this.moveForward *= 0.3F;
            }
        }
    }
}
