package com.gtnhrts.building.topdown.client.pathfinding;

import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.control.NavigationInputBridge;
import com.gtnhrts.navigation.pathing.MobilityMath;
import com.gtnhrts.building.topdown.client.network.RtsClientPacketGateway;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.block.Block;
import com.gtnhrts.building.topdown.platform.block.BlockState;
import net.minecraft.init.Blocks;
import net.minecraft.potion.Potion;
import net.minecraft.potion.PotionEffect;
import com.gtnhrts.building.topdown.platform.math.AxisAlignedBB;
import com.gtnhrts.building.topdown.platform.math.BlockPos;
import com.gtnhrts.building.topdown.platform.math.Vec3d;
import net.minecraftforge.common.ForgeHooks;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/**
 * 俯视点选移动。飞行、跨高度移动与精准降落复用通用寻路器，地面及自定义模式保留原移动策略。
 * <p>
 * 使用 {@link RtsMovementModeRegistry} 根据玩家当前姿态/状态选择合适的
 * {@link MovementModeHandler}，由其按移动模式分别处理速度计算、速度维度（2D/3D）、
 * 疾跑规则以及卡住时的脱困行为。
 * <p>
 * 在 {@link TickEvent.ClientTickEvent} START 阶段（本地玩家更新前）运行，由客户端
 * 自身物理引擎处理速度变化，行走动画、碰撞检测与位置同步（{@code ServerboundMovePlayerPacket}）
 * 均会自动生效。
 * <p>
 * 其他模组可通过 {@link RtsMovementModeRegistry#register(MovementModeHandler, int)}
 * 或监听 {@link RtsMovementModeRegistry.RegisterMovementModeEvent} 注册自定义移动模式。
 */
@SideOnly(Side.CLIENT)
public final class RtsClientPathfinding {

    private static BlockPos target = null;
    private static MovementModeHandler previousMode = null;
    private static BlockPos highlightedTarget = null;
    private static long highlightFadeStartedAtMs = 0L;
    private static boolean highlightFading = false;
    /**
     * 当 &gt; 0 时，目标点 Y 轴偏移量（单位：格）。
     * 用于「飞到目标上方」模式（Ctrl + 双击右键），
     * 到达判定也要求 3D 接近（不含 horizontal-only 检查）。
     */
    private static int targetYOffset = 0;
    private static Goal navigationGoal;
    private static EntityPlayerSP navigatingPlayer;

    /** 到达判定：水平距离平方阈值。 */
    private static final double REACH_DISTANCE_SQ = 0.1 * 0.1;
    /** 向量零长度判断阈值，避免除零。 */
    private static final double EPSILON = 0.01;
    private static final long TARGET_HIGHLIGHT_FADE_MS = 350L;

    private RtsClientPathfinding() {}

    /** 对玩家碰撞箱覆盖到的方块应用 1.12 方块碰撞减速效果。 */
    private static Vec3d applyEntityInsideSlow(EntityPlayerSP player, Vec3d velocity) {
        AxisAlignedBB box = com.gtnhrts.building.topdown.platform.math.AxisAlignedBB.fromNative(player.boundingBox);
        BlockPos min = new BlockPos(box.minX, box.minY, box.minZ);
        BlockPos max = new BlockPos(box.maxX, box.maxY, box.maxZ);
        Vec3d result = velocity;
        for (BlockPos.MutableBlockPos pos : BlockPos.getAllInBoxMutable(min, max)) {
            BlockState state = BlockState.fromWorld(player.worldObj, pos);
            if (state.getBlock() == Blocks.soul_sand) {
                result = new Vec3d(result.x * 0.4D, result.y, result.z * 0.4D);
            } else if (state.getBlock() == Blocks.web) {
                result = new Vec3d(result.x * 0.25D, result.y * 0.05D, result.z * 0.25D);
            }
        }
        return result;
    }

    /**
     * 开始驱动本地玩家朝 {@code target} 移动。
     * 同时向服务端发送数据包以便服务端跟踪与清理。
     */
    public static void goTo(BlockPos target) {
        stopMovement();
        RtsClientPathfinding.target = target.toImmutable();
        targetYOffset = 0;
        setHighlightedTarget(RtsClientPathfinding.target);
        RtsClientPacketGateway.sendPathfindingGoTo(target);
    }

    /**
     * 开始驱动本地玩家移动并<strong>降落在目标方块顶面</strong>，采用 3D 到达判定（同时检查 XZ 与 Y 距离）。
     * <p>
     * 与飞行模式下仅做水平到达判定的 {@link #goTo(BlockPos)} 不同，此方法会强制玩家抵达
     * 方块上表面位置（上方 {@code yOffset = 1} 格处）。
     * <p>
     * 专为飞行状态下按住 Ctrl + 双击右键触发的精准降落设计。
     *
     * @param target  要降落的目标方块坐标
     * @param yOffset 方块上方的垂直偏移量（传入 1 表示降落在顶面）
     */
    public static void goToAbove(BlockPos target, int yOffset) {
        stopMovement();
        RtsClientPathfinding.target = target.toImmutable();
        targetYOffset = Math.max(1, yOffset);
        setHighlightedTarget(RtsClientPathfinding.target);
        RtsClientPacketGateway.sendPathfindingGoTo(target);
    }

    /**
     * 取消当前激活的自动移动，并清理上一移动模式状态。
     */
    public static void cancel() {
        stopMovement();
        clearHighlightedTarget();
    }

    /** 点地移动也走原版双击跳跃，在玩家采样输入后、判断双击前写入这一拍。 */
    public static void applyTakeoffInput(EntityPlayerSP player) {
        if (player == null || player != navigatingPlayer || navigationGoal == null) return;
        NavigationEngine nav = NavigationEngine.get();
        if (!nav.ownsGoal(navigationGoal) || !nav.controlsFlightInput()
                || !NavigationInputBridge.isActive() || player.movementInput == null) return;
        // 使用通用寻路器当前这一刻的指令，避免两套起飞按键相互覆盖。
        player.movementInput.jump = nav.input().isForced(InputOverrideHandler.Input.JUMP);
        player.movementInput.sneak = nav.input().isForced(InputOverrideHandler.Input.SNEAK);
    }

    private static void stopMovement() {
        if (navigationGoal != null && NavigationEngine.get().ownsGoal(navigationGoal)) NavigationEngine.get().cancel();
        navigationGoal = null;
        navigatingPlayer = null;
        target = null;
        targetYOffset = 0;
        EntityPlayerSP player = Minecraft.getMinecraft().thePlayer;
        if (previousMode != null && player != null) {
            previousMode.onDeactivate(player);
        }
        previousMode = null;
    }

    private static void finishArrived() {
        stopMovement();
        beginHighlightFade();
    }

    /**
     * 若当前正在执行自动移动，则返回 {@code true}。
     */
    public static boolean isMoving() {
        return target != null;
    }

    public static MoveTargetHighlight getMoveTargetHighlight() {
        if (highlightedTarget == null) {
            return null;
        }
        if (!highlightFading) {
            return new MoveTargetHighlight(highlightedTarget, 1.0F);
        }
        long elapsed = System.currentTimeMillis() - highlightFadeStartedAtMs;
        if (elapsed >= TARGET_HIGHLIGHT_FADE_MS) {
            clearHighlightedTarget();
            return null;
        }
        float alpha = 1.0F - (elapsed / (float) TARGET_HIGHLIGHT_FADE_MS);
        return new MoveTargetHighlight(highlightedTarget, Math.max(0.0F, alpha));
    }

   /**
     * 在 {@link TickEvent.ClientTickEvent} START 阶段（{@code aiStep()} 之前）调用。
     * 将玩家速度设为朝向目标，并调整玩家面朝方向。
     */
    public static void tickPre() {
        if (target == null) return;

        // 确保在首个 tick 时完成注册表初始化
        RtsMovementModeRegistry.init();

        Minecraft mc = Minecraft.getMinecraft();
        EntityPlayerSP player = mc.thePlayer;
        if (player == null || mc.theWorld == null || !ClientRtsController.get().isEnabled()) {
            cancel();
            return;
        }

        NavigationEngine nav = NavigationEngine.get();
        if (navigationGoal != null) {
            if (navigatingPlayer != player) cancel();
            else if (nav.ownsGoal(navigationGoal)) return;
            else if (nav.getState() == NavigationEngine.State.ARRIVED && nav.getLastEndpoint() != null
                    && navigationGoal.isInGoal(nav.getLastEndpoint())) finishArrived();
            else cancel();
            return;
        }
        // 生产、采矿等任务可能已接手移动。俯视目标不能覆盖别的任务。
        if (nav.isBusy()) {
            cancel();
            return;
        }

        double feetY = player.boundingBox == null ? player.posY - player.yOffset : player.boundingBox.minY;
        Vec3d playerPos = new Vec3d(player.posX, feetY, player.posZ);
        Vec3d targetPos = computeTargetPos();
        Vec3d toTarget = targetPos.subtract(playerPos);
        Vec3d horizontal = new Vec3d(toTarget.x, 0.0D, toTarget.z);
        double horizontalDist = horizontal.length();

        // ── 朝向目标（偏航角 yaw） ──
        if (RtsConfig.automationCamera) faceTarget(player, toTarget);

        // ── 解析当前移动模式 ──
        MovementModeHandler handler = RtsMovementModeRegistry.findActive(player);
        if (handler == BuiltinMovementModes.FLYING || handler == BuiltinMovementModes.WALKING) {
            int x = target.getX(), z = target.getZ();
            // 显式空中目标落在禁飞区内时也要回到被点击方块的表面，不能把偏移后的空中 Y 当作地面。
            double surface = targetYOffset > 1 ? getBlockSurfaceY(target) : targetPos.y;
            int landingY = MobilityMath.computeFeetBlockY(surface, true);
            com.gtnhrts.world.StorageAccessConfig.get().ensureLoadedCurrent();
            var destination = TopDownDestination.resolve(target.getY(), surface, targetYOffset,
                    InputOverrideHandler.getPlayerFeet(player).y, nav.isActuallyFlying(mc) && !nav.input().walkOnly(),
                    InputOverrideHandler.isStandableTile(mc.theWorld, x, landingY, z), RtsConfig.movementStrategy.canTakeOff());
            if (!nav.permitsFlight(x,destination.y(),z)) {
                destination = new TopDownDestination(landingY, true);
            }
            if (destination.y() < 1 || destination.y() > 253) {
                cancel();
                return;
            }
            if (previousMode != null) previousMode.onDeactivate(player);
            previousMode = null;
            navigatingPlayer = player;
            navigationGoal = new Goals.GoalBlock(x, destination.y(), z);
            nav.setGoalAndPath(navigationGoal, false, false, true, destination.land());
            return;
        }
        MovementParams params = resolveMode(player, handler, toTarget, horizontalDist);
        if (params == null) {
            cancel();
            return;
        }

        // ── 到达判定 ──
        if (isArrived(playerPos, targetPos, params)) {
            finishArrived();
            return;
        }

        // ── 俯仰角 pitch ──
        if (RtsConfig.automationCamera) applyPitch(player, toTarget, horizontalDist, params);

        // ── 疾跑控制 ──
        applySprint(player, params);

        // ── 速度向量 ──
        applyVelocity(player, toTarget, horizontal, horizontalDist, targetPos, playerPos, params);

        // ── 卡住 / 碰撞处理 ──
        if (player.isCollidedHorizontally
                && targetPos.y > feetY + 0.2D) {
            handleStuck(player, params);
        }
    }

    // ==================================================================
    //  辅助方法
    // ==================================================================

    /**
     * 根据保存的 {@link #target} 方块计算 3D 目标坐标，并由 {@link #targetYOffset} 决定目标 Y 高度。
     * <p>
     * 普通模式（{@code targetYOffset == 0}）：使用目标方块碰撞箱的实际顶面高度。
     * 这样能够正确兼容台阶（顶面 Y+0.5）、地毯（Y+0.0625）、楼梯以及无碰撞体积方块
     * （空气、火把等——会向下回退取下方方块的顶面）。
     * <p>
     * 双击降落也按实际支撑面选落点。只有更大的显式偏移才指定悬停高度。
     */
    private static Vec3d computeTargetPos() {
        double y;
        if (targetYOffset > 1) {
            y = target.getY() + targetYOffset;
        } else {
            y = getBlockSurfaceY(target);
        }
        return new Vec3d(target.getX() + 0.5D, y, target.getZ() + 0.5D);
    }

    /**
     * 根据 {@code pos} 处方块的实际碰撞箱，计算并返回该方块顶面的 Y 坐标。
     * <ul>
     *   <li>完整方块 → Y+1.0</li>
     *   <li>下半砖 → Y+0.5</li>
     *   <li>地毯 → Y+0.0625</li>
     *   <li>无碰撞体积（空气、火把等） → 下方方块的顶面</li>
     *   <li>连续两格均无碰撞体积 → 使用目标所在格高度，不要求着陆</li>
     * </ul>
     */
    private static double getBlockSurfaceY(BlockPos pos) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null) return pos.getY() + 1.0D;

        BlockState state = BlockState.fromWorld(mc.theWorld, pos);
        AxisAlignedBB collision = state.getCollisionBoundingBox(mc.theWorld, pos);

        if (collision != null) return TopDownDestination.surface(pos.getY(), collision.maxY, Double.NaN);
        BlockPos below = pos.down();
        AxisAlignedBB support = BlockState.fromWorld(mc.theWorld, below).getCollisionBoundingBox(mc.theWorld, below);
        return TopDownDestination.surface(pos.getY(), Double.NaN, support == null ? Double.NaN : support.maxY);
    }

    /**
     * 设置玩家偏航角（yaw）使其面朝目标方向。
     */
    private static void faceTarget(EntityPlayerSP player, Vec3d toTarget) {
        float yaw = (float) Math.toDegrees(Math.atan2(-toTarget.x, toTarget.z));
        player.rotationYaw = yaw;
        player.setRotationYawHead(yaw);
        player.renderYawOffset = yaw;
        player.prevRenderYawOffset = yaw;
    }

    /**
     * 从注册表解析当前适用的移动模式，跟踪模式切换生命周期，并返回移动参数。
     *
     * @return 移动参数；若未匹配到可用模式则返回 {@code null}
     */
    private static MovementParams resolveMode(EntityPlayerSP player, MovementModeHandler currentMode,
                                               Vec3d toTarget, double horizontalDist) {
        if (currentMode == null) return null;
        if (currentMode != previousMode) {
            if (previousMode != null) previousMode.onDeactivate(player);
            currentMode.onActivate(player);
            previousMode = currentMode;
        }
        return currentMode.computeParams(player, toTarget, horizontalDist);
    }

    private static boolean isArrived(Vec3d playerPos,
                                     Vec3d targetPos, MovementParams params) {
        double dx = playerPos.x - targetPos.x;
        double dz = playerPos.z - targetPos.z;
        double horizDistSq = dx * dx + dz * dz;
        if (targetYOffset > 0) return horizDistSq < 0.25 && Math.abs(playerPos.y - targetPos.y) < 0.5;
        return horizDistSq < REACH_DISTANCE_SQ
                && (params.arrivalCheckHorizontalOnly() || playerPos.y >= targetPos.y - 0.05);
    }

    /**
     * 根据移动模式设置玩家俯仰角（pitch）。
     * <ul>
     *   <li>输入驱动模式（鞘翅）：仅在精准降落时将俯仰角对准目标；普通飞越保持当前俯仰角。</li>
     *   <li>速度驱动模式：俯仰角保持水平（垂直位移由速度向量直接控制）。</li>
     * </ul>
     */
    private static void applyPitch(EntityPlayerSP player, Vec3d toTarget,
                                   double horizontalDist, MovementParams params) {
        if (params.useInputSystem()) {
            if (targetYOffset > 0) {
                float pitch = (float) -Math.toDegrees(Math.atan2(toTarget.y, horizontalDist + EPSILON));
                player.rotationPitch = pitch;
            }
            // 飞越模式：保持当前俯仰角不变
        } else {
            player.rotationPitch = 0.0F;
        }
    }

    /**
     * 根据当前模式的 {@link MovementParams#allowSprint()} 配置应用疾跑规则。
     */
    private static void applySprint(EntityPlayerSP player, MovementParams params) {
        if (params.allowSprint()) {
            boolean canSprint = !player.capabilities.isFlying
                    && player.getFoodStats().getFoodLevel() > 6
                    && !player.isUsingItem()
                    && (player.onGround || player.isInWater() || player.handleLavaMovement());
            player.setSprinting(canSprint);
        } else {
            player.setSprinting(false);
        }
    }

    /**
     * 通过输入系统（鞘翅模式）或直接写入运动速度字段（其他模式）向玩家施加朝向目标的速度。
     */
    private static void applyVelocity(EntityPlayerSP player, Vec3d toTarget, Vec3d horizontal,
                                       double horizontalDist, Vec3d targetPos, Vec3d playerPos,
                                       MovementParams params) {
        if (params.useInputSystem()) {
            // 鞘翅模式：forwardImpulse = +1 等效于按下 W 键，激活向前推力。
            // 上方调整后的俯仰角会自然引导玩家滑翔至目标点。
            player.movementInput.moveForward = 1.0F;
            player.velocityChanged = true;
            return;
        }

        if (horizontalDist <= EPSILON && !params.threeDimensional()) return;

        double speed = params.speed();
        // 接近目标时按比例减速，防止冲过头
        double remaining = params.threeDimensional() ? toTarget.length() : horizontalDist;
        if (params.applyApproachSlowdown() && remaining < 0.5) {
            speed *= remaining / 0.5;
        }

        if (params.threeDimensional()) {
            // 3D 速度：直接朝目标三维方向游动/移动
            double dist3D = toTarget.length();
            if (dist3D > EPSILON) {
                Vec3d velocity = toTarget.scale(speed / dist3D);
                setVelocity(player, velocity);
            }
        } else {
            // 2D 速度：仅控制水平方向移动
            Vec3d velocity = horizontal.scale(speed / horizontalDist);

            if (targetYOffset > 0) {
                // 精准降落：施加平缓的垂直方向引导速度
                double dy = targetPos.y - playerPos.y;
                double vertSpeed = Math.min(Math.abs(dy) * 0.15, 0.4) * Math.signum(dy);
                velocity = new Vec3d(velocity.x, vertSpeed, velocity.z);
            } else {
                velocity = new Vec3d(velocity.x, player.motionY, velocity.z);
            }

            if (params.applyEntityInsideSlow()) {
                velocity = applyEntityInsideSlow(player, velocity);
            }
            setVelocity(player, velocity);
        }

        player.velocityChanged = true;
    }

    /**
     * 根据当前模式配置的 {@link MovementParams.StuckBehavior} 处理撞墙或被障碍物卡住的情况。
     */
    private static void handleStuck(EntityPlayerSP player, MovementParams params) {
        MovementParams.StuckBehavior behavior = params.stuckBehavior();
        if (behavior == null || behavior == MovementParams.StuckBehavior.NONE) return;

        switch (behavior) {
            case JUMP:
                if (player.onGround) {
                    double jumpSpeed = 0.42D;
                    PotionEffect jumpBoost = player.getActivePotionEffect(Potion.jump);
                    if (jumpBoost != null) {
                        jumpSpeed += 0.1D * (jumpBoost.getAmplifier() + 1);
                    }
                    player.motionY = jumpSpeed;
                    player.isAirBorne = true;
                    player.velocityChanged = true;
                    ForgeHooks.onLivingJump(player);
                }
                break;
            case FLOAT_UP:
                // LivingEntity.travel() 在水中每 tick 会对 deltaMovement.y 增加 +0.04
                // （自然浮力）。此处复现该浮力效果，使玩家在受阻时平缓上浮，
                // 与原版流体表现保持一致。
                // 关键：必须清零水平速度——否则游泳分支每 tick 都会把玩家继续顶向岸边墙面，
                // 导致玩家无法上浮并爬上岸。
                // （续上：清零水平速度后即可正常上浮脱困。）
                double floatSpeed = player.isInWater() ? 0.04 : 0.02;
                player.motionX = 0.0D;
                player.motionY = floatSpeed;
                player.motionZ = 0.0D;
                player.velocityChanged = true;
                break;
            case FLY_UP:
                // 飞行受阻时给予平缓的向上推力以越过障碍物
                player.motionY = 0.1D;
                player.velocityChanged = true;
                break;
            default:
                break;
        }
    }

    private static void setVelocity(EntityPlayerSP player, Vec3d velocity) {
        player.motionX = velocity.x;
        player.motionY = velocity.y;
        player.motionZ = velocity.z;
    }

    private static void setHighlightedTarget(BlockPos pos) {
        highlightedTarget = pos == null ? null : pos.toImmutable();
        highlightFadeStartedAtMs = 0L;
        highlightFading = false;
    }

    private static void beginHighlightFade() {
        if (highlightedTarget == null) {
            return;
        }
        highlightFadeStartedAtMs = System.currentTimeMillis();
        highlightFading = true;
    }

    private static void clearHighlightedTarget() {
        highlightedTarget = null;
        highlightFadeStartedAtMs = 0L;
        highlightFading = false;
    }

    /** Java 8 下替代 record 的不可变渲染快照。 */
    public static final class MoveTargetHighlight {
        private final BlockPos target;
        private final float alpha;

        public MoveTargetHighlight(BlockPos target, float alpha) {
            this.target = target.toImmutable();
            this.alpha = alpha;
        }

        public BlockPos target() { return target; }
        public float alpha() { return alpha; }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof MoveTargetHighlight)) return false;
            MoveTargetHighlight that = (MoveTargetHighlight) other;
            return Float.compare(alpha, that.alpha) == 0 && target.equals(that.target);
        }

        @Override
        public int hashCode() {
            return 31 * target.hashCode() + Float.floatToIntBits(alpha);
        }

        @Override
        public String toString() {
            return "MoveTargetHighlight[target=" + target + ", alpha=" + alpha + ']';
        }
    }
}
