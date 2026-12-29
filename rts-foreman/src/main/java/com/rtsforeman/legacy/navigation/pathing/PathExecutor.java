package com.rtsforeman.legacy.navigation.pathing;

import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.features.mining.MiningManager;
import com.rtsforeman.legacy.features.mining.automation.LavaSafetyPlugger;
import com.rtsforeman.legacy.navigation.api.Rotation;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler.Input;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.navigation.world.FallingBlockWait;
import com.rtsforeman.legacy.navigation.world.GtnhMobilityInspector;
import com.rtsforeman.legacy.navigation.world.MinecraftWorldView;
import com.rtsforeman.legacy.navigation.world.ToolSet1710;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDoor;
import net.minecraft.block.BlockFenceGate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.init.Blocks;

/**
 * 通过真实的 MovementInput 与 PlayerControllerMP 逐步执行计算出的 {@link PathResult}，
 * 支持速度自适应路径点转向（兼容量子护腿）、非创造喷气背包/直升机背包推力控制，
 * 以及超净间木门自动随手关门。
 */
public final class PathExecutor {
    private static final double OFF_PATH_LIMIT_SQ = 3.2 * 3.2;
    private static final int STEP_TIMEOUT_TICKS = 100;
    private static final int FLIGHT_STEP_TIMEOUT_TICKS = 140;

    private final PathResult path;
    private final IWorldView worldView;
    private final boolean allowBreak;
    private final boolean allowPlace;
    private int index; // 当前步进下标（正在从 positions[index] 移向 positions[index+1]）
    private int ticksOnStep;
    private int stairIndex = -1;
    private int stairWalkTicks;
    private int stairPlacementTicks;
    private int tickNumber;
    private int nextGroundJumpTick;
    private final boolean allowFlight;
    private final WalkProgress walkProgress = new WalkProgress();
    private boolean blockedWalkingStep;
    private int breakTicksOnStep;
    private final FallingBlockWait fallingBlocks = new FallingBlockWait();
    private int scaffoldCooldownTicks;
    private int doorClickCooldown;
    private BlockPos3 openedDoorToClose;
    /** [FIX-066]：仅在门无压力板且无脉冲按钮而不得不扳动拉杆开门时记录该拉杆坐标，穿门后若仍可触及则自动扳回关门。 */
    private BlockPos3 openedLeverToClose;
    /** [FIX-066]：角色已站上进门侧压力板正中心等待服务端同步铁门/防爆门打开状态的累计 tick 数。 */
    private int plateStandWaitTicks;
    private int plateWaitStepIndex = -1;
    private final boolean exactDestination;
    private boolean straightWalk;
    private double bestRemaining;
    private boolean finished;
    private boolean failed;

    public PathExecutor(PathResult path) {
        this(path, RtsConfig.allowPathBreakBlocks, RtsConfig.allowPathPlaceBlocks);
    }

    public PathExecutor(PathResult path, boolean allowBreak) {
        this(path, allowBreak, RtsConfig.allowPathPlaceBlocks);
    }

    public PathExecutor(PathResult path, boolean allowBreak, boolean allowPlace) {
        this(path, allowBreak, allowPlace, true);
    }

    public PathExecutor(PathResult path, boolean allowBreak, boolean allowPlace, boolean allowFlight) {
        this(path, allowBreak, allowPlace, allowFlight, null);
    }

    public PathExecutor(PathResult path, boolean allowBreak, boolean allowPlace, boolean allowFlight, IWorldView worldView) {
        this(path, allowBreak, allowPlace, allowFlight, worldView, false);
    }

    public PathExecutor(PathResult path, boolean allowBreak, boolean allowPlace, boolean allowFlight,
                        IWorldView worldView, boolean exactDestination) {
        this.exactDestination = exactDestination;
        this.worldView = worldView;
        this.allowFlight = allowFlight;
        this.path = path;
        this.allowBreak = allowBreak;
        this.allowPlace = allowPlace;
        this.index = 0;
    }

    /** 纯 Java 无头可测试的一次性垫脚方块分类器（零 Minecraft 类引用，Bug #12）。 */
    public static final class ScaffoldPolicy {
        private ScaffoldPolicy() {}

        public static boolean isDisposableScaffoldBlockId(String registryId) {
            if (registryId == null || registryId.isEmpty()) return false;
            String id = registryId.toLowerCase(java.util.Locale.ROOT);
            return id.equals("minecraft:dirt")
                    || id.equals("minecraft:cobblestone")
                    || id.equals("minecraft:stone")
                    || id.equals("minecraft:netherrack")
                    || id.equals("minecraft:planks")
                    || id.equals("minecraft:end_stone")
                    || id.contains("scaffold");
        }
    }

    public static boolean isDisposableScaffoldBlockId(String registryId) {
        return ScaffoldPolicy.isDisposableScaffoldBlockId(registryId);
    }

    /** 返回主物品栏（0..35）中一次性实心垫脚方块的槽位下标；若未携带则返回 -1。 */
    public static int findScaffoldSlotInInventory(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return -1;
        for (int i = 0; i < mc.thePlayer.inventory.mainInventory.length; i++) {
            net.minecraft.item.ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || st.stackSize <= 0 || !(st.getItem() instanceof net.minecraft.item.ItemBlock)) continue;
            Object reg = net.minecraft.item.Item.itemRegistry.getNameForObject(st.getItem());
            if (reg != null && isDisposableScaffoldBlockId(String.valueOf(reg))) {
                return i;
            }
        }
        return -1;
    }

    public static boolean hasScaffoldBlock(Minecraft mc) {
        return findScaffoldSlotInInventory(mc) >= 0;
    }

    public PathResult getPath() {
        return path;
    }

    public boolean straightWalk() { return straightWalk; }

    /** Only collapse an ordinary flat path. Leave stairs, doors, precise mining and flight
     * with the original per-cell executor. Keep the A* nodes for diagnostics and recovery. */
    public void tryStraightWalk(Minecraft mc) {
        EntityPlayerSP player = mc.thePlayer;
        if (player == null || mc.theWorld == null || !player.onGround || exactDestination
                || allowFlight || path.length() < 3 || !path.reachedGoal) return;
        int y = path.start().y;
        for (BlockPos3 p : path.positions) {
            if (p.y != y || !openFloor(mc, p.x, y, p.z)) return;
        }
        straightWalk = clearSegment(mc, Double.POSITIVE_INFINITY);
        bestRemaining = Double.POSITIVE_INFINITY;
    }

    private boolean openFloor(Minecraft mc, int x, int y, int z) {
        var w = mc.theWorld;
        if (!w.blockExists(x, y, z) || !w.isAirBlock(x, y, z) || !w.isAirBlock(x, y + 1, z)) return false;
        Block floor = w.getBlock(x, y - 1, z);
        return floor.isNormalCube() && !InputOverrideHandler.isDangerousStandBlock(floor)
                && floor != Blocks.soul_sand && floor != Blocks.farmland
                && worldView.canWalkOn(x, y - 1, z) && !worldView.isElevatorBlock(x, y - 1, z);
    }

    /** Sample the swept footprint in quarter-block increments. Pad by half a sample on either
     * side so a diagonal cannot cut through a corner or skip a gap between samples. */
    private boolean clearSegment(Minecraft mc, double limit) {
        EntityPlayerSP player = mc.thePlayer;
        BlockPos3 dest = path.dest();
        if (Math.abs(player.boundingBox.minY - dest.y) > 0.05D) return false;
        double dx = dest.x + 0.5 - player.posX, dz = dest.z + 0.5 - player.posZ;
        double length = Math.hypot(dx, dz);
        double radius = player.width * 0.5 + 0.126;
        int samples = Math.max(1, (int) Math.ceil(length * 4));
        for (int i = 0; i <= samples && i <= limit * 4; i++) {
            double x = player.posX + dx * i / samples, z = player.posZ + dz * i / samples;
            for (int bx = (int) Math.floor(x - radius); bx <= (int) Math.floor(x + radius); bx++)
                for (int bz = (int) Math.floor(z - radius); bz <= (int) Math.floor(z + radius); bz++)
                    if (!openFloor(mc, bx, dest.y, bz)) return false;
        }
        return true;
    }

    private void tickStraight(Minecraft mc, InputOverrideHandler input) {
        EntityPlayerSP player = mc.thePlayer;
        double dx = path.dest().x + 0.5 - player.posX, dz = path.dest().z + 0.5 - player.posZ;
        double remaining = Math.hypot(dx, dz);
        if (remaining + 0.08 < bestRemaining) {
            bestRemaining = remaining;
            ticksOnStep = 0;
        }
        // Never resume an arbitrary old grid step after a new obstruction. Replan from here.
        if (++ticksOnStep > 25 || !clearSegment(mc, Math.max(3, Math.hypot(player.motionX, player.motionZ) * 4))) {
            failed = true;
            input.clearLookTarget();
            return;
        }
        Rotation heading = new Rotation((float) Math.toDegrees(Math.atan2(-dx, dz)), 0);
        input.setWalkLookTarget(heading, heading, RtsConfig.freeLook);
        input.setInput(Input.MOVE_FORWARD, true);
        input.setInput(Input.SPRINT, RtsConfig.allowSprint && remaining > 1.5
                && player.getFoodStats().getFoodLevel() > 6 && !GtnhMobilityInspector.inspect(player).hasHighSpeed);
    }

    public boolean isOnStairStep() {
        if (index >= path.moves.size()) return false;
        MoveType move = path.moves.get(index);
        return StairMovement.horizontalRiseOrDrop(move)
                && Math.abs(path.positions.get(index + 1).y - path.positions.get(index).y) == 1;
    }

    public int getIndex() {
        return index;
    }

    public boolean hasBlockedWalkingStep() {
        return blockedWalkingStep;
    }

    public boolean hasReachedGoal(BlockPos3 feet) {
        return exactDestination ? path.dest().equals(feet) : path.goal.isInGoal(feet);
    }

    private boolean hasReachedSafeRestingGoal(net.minecraft.world.World world, BlockPos3 feet) {
        if (!hasReachedGoal(feet)) {
            return false;
        }
        if (exactDestination || path.goal.allowsStoppingInDoorwayAt(feet.x, feet.y, feet.z)) {
            return true;
        }
        return !isDoorOrGateTile(world, feet.x, feet.y, feet.z);
    }

    public boolean isFinished() {
        return finished;
    }

    public boolean isFailed() {
        return failed;
    }

    public static double computeArrivalRadius(double horizSpeed, boolean hasSpeedLeggings, boolean isFinalNode) {
        return MobilityMath.computeArrivalRadius(horizSpeed, hasSpeedLeggings, isFinalNode);
    }

    public static boolean shouldSprintSegment(PathResult path, int index, boolean hasSpeedLeggings) {
        return MobilityMath.shouldSprintSegment(path, index, hasSpeedLeggings);
    }

    public void tick(Minecraft mc, InputOverrideHandler input) {
        if (finished || failed) return;
        tickNumber++;
        EntityPlayerSP player = mc.thePlayer;
        if (player == null || mc.theWorld == null) {
            failed = true;
            return;
        }

        if (doorClickCooldown > 0) doorClickCooldown--;
        input.clearAllKeys();

        // 已到达最终节点
        if (index >= path.length() - 1) {
            finished = true;
            input.clearLookTarget();
            return;
        }

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);
        boolean stableHeight = allowFlight || player.onGround || player.isInWater() || player.isOnLadder();
        if (stableHeight && !isOnStairStep() && hasReachedSafeRestingGoal(mc.theWorld, feet)) {
            finished = true;
            input.clearLookTarget();
            return;
        }

        if (straightWalk) {
            tickStraight(mc, input);
            return;
        }

        GtnhMobilityInspector.MobilityProfile mob = GtnhMobilityInspector.inspect(player);
        double horizSpeed = Math.hypot(player.motionX, player.motionZ);
        boolean highSpeedMode = mob.hasHighSpeed || horizSpeed > 0.36;
        double feetY = player.boundingBox.minY;

        // 若玩家已到达或在平坦直线/45 度斜线上提前越过中间点，则推进下标（绝不跨越 >=90 度转角，严禁跳过门前压力板、闭合门节点或穿门出口完整格，FIX-066）
        int maxLookAhead = MobilityMath.maxSafeLookAheadIndex(path, index);
        for (int k = index + 1; k <= maxLookAhead; k++) {
            BlockPos3 kp = path.positions.get(k);
            BlockPos3 prevKp = path.positions.get(k - 1);
            if (isPressurePlateOrDoorTile(mc.theWorld, kp.x, kp.y, kp.z)
                    || isDoorOrGateTile(mc.theWorld, prevKp.x, prevKp.y, prevKp.z)) {
                maxLookAhead = k;
                break;
            }
        }
        for (int lookAhead = maxLookAhead; lookAhead > index; lookAhead--) {
            BlockPos3 node = path.positions.get(lookAhead);
            BlockPos3 prevNode = path.positions.get(lookAhead - 1);
            double rad = isDoorOrGateTile(mc.theWorld, prevNode.x, prevNode.y, prevNode.z)
                    ? MobilityMath.RedstoneDoorPolicy.DOORWAY_EXIT_CLEAR_RADIUS
                    : (isPressurePlateOrDoorTile(mc.theWorld, node.x, node.y, node.z)
                            ? MobilityMath.RedstoneDoorPolicy.PRESSURE_PLATE_CENTER_RADIUS
                            : MobilityMath.computeLookAheadRadiusForNode(path, index, lookAhead, horizSpeed, highSpeedMode));
            if (stableHeight && (!exactDestination || lookAhead < path.length() - 1 || node.equals(feet))
                    && MobilityMath.isYMatchedForStep(feetY, feet.y, node.y)
                    && horizontalDistSq(player, node) <= rad * rad) {
                index = lookAhead;
                ticksOnStep = 0;
                if (index >= path.length() - 1) {
                    finished = true;
                    input.clearLookTarget();
                    return;
                }
                break;
            }
        }

        // 检查是否偏离当前路径段过远（为 OpenBlocks 电梯、飞行及安全跌落放宽垂直容差）
        BlockPos3 src = path.positions.get(index);
        BlockPos3 dst = path.positions.get(index + 1);
        MoveType move = path.moves.get(index);

        boolean stair = isOnStairStep();
        if (stair && stairIndex != index) {
            stairIndex = index;
            stairWalkTicks = 0;
            stairPlacementTicks = 0;
        }
        if (stair && move.dy > 0 && feet.y < src.y) {
            failed = true;
            input.clearLookTarget();
            return;
        }
        if (stair && StairMovement.atLanding(feet, dst, move.dx, move.dz)
                && (move.dy > 0 || player.isInWater() || feetY - dst.y < 0.5)) {
            index++;
            ticksOnStep = 0;
            breakTicksOnStep = 0;
            if (index >= path.length() - 1) finished = true;
            input.clearLookTarget();
            return;
        }

        double distSrcSq = src.distSq(player.posX, feetY, player.posZ);
        double distDstSq = dst.distSq(player.posX, feetY, player.posZ);
        boolean verticalSpecial = (move == MoveType.ELEVATOR_UP || move == MoveType.ELEVATOR_DOWN
                || move == MoveType.FLIGHT_UP || move == MoveType.FLIGHT_DOWN || Math.abs(dst.y - src.y) > 3);
        double baseOffLimitSq = highSpeedMode ? (4.5 * 4.5) : OFF_PATH_LIMIT_SQ;
        double offLimitSq = verticalSpecial
                ? Math.max(baseOffLimitSq, (Math.abs(dst.y - src.y) + 4.5) * (Math.abs(dst.y - src.y) + 4.5))
                : baseOffLimitSq;
        if (Math.min(distSrcSq, distDstSq) > offLimitSq) {
            failed = true;
            input.clearLookTarget();
            return;
        }

        // 第 8 项：每当挖掘或打通隧道时执行瞬时堵岩浆安全检查！
        if ((allowBreak || RtsConfig.allowPathBreakBlocks)
                && LavaSafetyPlugger.tryInstantPlugNearbyLava(mc, input)) {
            ticksOnStep = Math.min(ticksOnStep, 20);
            return;
        }

        // 第 7 项：执行 OpenBlocks 电梯升降（在电梯方块上居中并触发跳跃/潜行！）
        if (move == MoveType.ELEVATOR_UP || move == MoveType.ELEVATOR_DOWN) {
            ticksOnStep++;
            if (ticksOnStep > STEP_TIMEOUT_TICKS) {
                failed = true;
                input.clearLookTarget();
                return;
            }
            double ex = (src.x + 0.5) - player.posX;
            double ez = (src.z + 0.5) - player.posZ;
            if (Math.abs(feetY - dst.y) < 0.6) {
                index++;
                ticksOnStep = 0;
                return;
            }
            if (ex * ex + ez * ez > 0.16) {
                float yaw = (float) Math.toDegrees(Math.atan2(-ex, ez));
                input.setWalkLookTarget(new Rotation(yaw, 0.0F), new Rotation(yaw, 0.0F), RtsConfig.freeLook);
                input.setInput(Input.MOVE_FORWARD, true);
            } else {
                input.setInput(move == MoveType.ELEVATOR_UP ? Input.JUMP : Input.SNEAK, true);
            }
            return;
        }

        // 第 7 项：统一执行垂直飞行步进（创造飞行/重力胸甲、喷气背包/高级纳米/量子胸甲、直升机背包！）
        if (move == MoveType.FLIGHT_UP || move == MoveType.FLIGHT_DOWN) {
            ticksOnStep++;
            if (ticksOnStep > FLIGHT_STEP_TIMEOUT_TICKS || !allowFlight || !mob.canFlyOrJetpack) {
                failed = true;
                input.clearLookTarget();
                return;
            }
            boolean reachedY = (move == MoveType.FLIGHT_UP)
                    ? (feetY >= dst.y - 0.25)
                    : (feetY <= dst.y + 0.25);
            if (reachedY) {
                if (player.capabilities.isFlying && move == MoveType.FLIGHT_UP && index + 1 < path.moves.size()
                        && path.moves.get(index + 1) == MoveType.FLIGHT_UP) {
                    input.setInput(Input.JUMP, true);
                }
                index++;
                ticksOnStep = 0;
                if (index >= path.length() - 1 || hasReachedSafeRestingGoal(mc.theWorld, dst)) {
                    finished = true;
                    input.clearLookTarget();
                }
                return;
            }
            // 垂直升降期间温和保持水平居中于当前柱体，避免刮碰屋檐或天花板边缘
            double cx = (dst.x + 0.5) - player.posX;
            double cz = (dst.z + 0.5) - player.posZ;
            if (cx * cx + cz * cz > 0.22 * 0.22) {
                float yaw = (float) Math.toDegrees(Math.atan2(-cx, cz));
                input.setWalkLookTarget(new Rotation(yaw, 0.0F), new Rotation(yaw, 0.0F), RtsConfig.freeLook);
                input.setInput(Input.MOVE_FORWARD, true);
            }
            if (move == MoveType.FLIGHT_UP) {
                // 避免高推力喷气背包冲过目标高度 Y 太远
                boolean nearTopAndFast = (dst.y - feetY < 0.75) && (player.motionY > 0.32);
                if (!nearTopAndFast) {
                    input.setInput(Input.JUMP, true);
                }
            } else {
                // FLIGHT_DOWN：创造飞行、CopterPack 以及开启悬停模式的 IC2/GraviSuite 均需按住潜行键下降！
                if (mob.canCreativeFly || mob.isCopterPack || mob.isHoverMode) {
                    input.setInput(Input.SNEAK, true);
                } else {
                    // 非悬停模式喷气背包：依靠重力自然下落，并间歇点按跳跃键作为软着陆缓冲制动
                    double remY = feetY - dst.y;
                    if (player.motionY < -0.38 || (remY <= 1.4 && player.motionY < -0.22)) {
                        input.setInput(Input.JUMP, true);
                    }
                }
            }
            return;
        }

        ticksOnStep++;
        if (ticksOnStep > STEP_TIMEOUT_TICKS) {
            blockedWalkingStep = walkProgress.wasWalking(index, tickNumber);
            failed = true;
            input.clearLookTarget();
            return;
        }

        // 走过我们自己打开的木门后礼貌地随手关门（保持 GTNH 超净间洁净度维持 100%！）
        if (openedDoorToClose != null && doorClickCooldown == 0) {
            double doorDistSq = openedDoorToClose.distSq(player.posX, feetY, player.posZ);
            if (doorDistSq >= 1.6 * 1.6 && doorDistSq <= 4.0 * 4.0) {
                Block db = mc.theWorld.getBlock(openedDoorToClose.x, openedDoorToClose.y, openedDoorToClose.z);
                if (db instanceof BlockDoor && db != Blocks.iron_door
                        && ((BlockDoor) db).func_150015_f(mc.theWorld, openedDoorToClose.x, openedDoorToClose.y, openedDoorToClose.z)) {
                    InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, openedDoorToClose);
                    if (aim != null) {
                        input.setLookTarget(aim.rotation, false);
                        input.rightClickBlockNow(mc, aim);
                        doorClickCooldown = 6;
                    }
                }
                openedDoorToClose = null;
            } else if (doorDistSq > 4.2 * 4.2) {
                openedDoorToClose = null;
            }
        }
        if (openedLeverToClose != null && doorClickCooldown == 0) {
            double leverDistSq = openedLeverToClose.distSq(player.posX, feetY, player.posZ);
            if (leverDistSq >= 1.5 * 1.5 && leverDistSq <= 4.0 * 4.0) {
                Block lb = mc.theWorld.getBlock(openedLeverToClose.x, openedLeverToClose.y, openedLeverToClose.z);
                if (lb instanceof net.minecraft.block.BlockLever) {
                    InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, openedLeverToClose);
                    if (aim != null) {
                        HeadlessContainerHelper.markAutoNonGuiInteraction(800L);
                        input.setLookTarget(aim.rotation, false);
                        input.rightClickBlockNow(mc, aim);
                        doorClickCooldown = 6;
                    }
                }
                openedLeverToClose = null;
            } else if (leverDistSq > 4.2 * 4.2) {
                openedLeverToClose = null;
            }
        }

        // Bug #12：当路径需要垫方块时，执行临时搭脚手架 / 垂直垫高 / 搭桥逻辑
        if (scaffoldCooldownTicks > 0) scaffoldCooldownTicks--;
        boolean mining = MiningManager.get().getMiner().isActive();
        if (!stair && (allowPlace || (!mining && RtsConfig.allowPathPlaceBlocks))
                && tryExecuteScaffoldPlacement(mc, input, src, dst, move)) {
            return;
        }

        // 检查当前或目标位置脚部/头部是否存在关闭的可手开木门/栅栏门，并合规右键打开
        if (tryOpenBlockingDoor(mc, input, src, dst)) {
            return;
        }

        // 检查是否需要挖掘阻挡物（仅当当前目标或全局允许挖掘方块时生效）
        if ((stair || allowBreak || (!mining && RtsConfig.allowPathBreakBlocks)) && tryBreakBlocking(mc, input, src, dst, move)) {
            breakTicksOnStep++;
            if (breakTicksOnStep < 320) {
                ticksOnStep = Math.min(ticksOnStep, 20);
            }
            return;
        }
        breakTicksOnStep = 0;

        if (stair) {
            if (move.dy > 0) {
                BlockPos3 floor = dst.down();
                Block block = mc.theWorld.getBlock(floor.x, floor.y, floor.z);
                if (worldView != null ? !worldView.canWalkOn(floor.x, floor.y, floor.z)
                        : block.getMaterial().isReplaceable() || !block.getMaterial().blocksMovement()) {
                    if (!allowPlace || !tryExecuteScaffoldPlacement(mc, input, src, dst, move)) {
                        failed = true;
                    }
                    return;
                }
                if (walkProgress.observe(index, tickNumber, Math.sqrt(horizontalDistSq(player, dst)), player.isCollidedHorizontally)) {
                    failed = blockedWalkingStep = true;
                    input.clearLookTarget();
                    return;
                }
                StairMovement.ascend(mc.theWorld, player, input, src, dst, feet);
            } else {
                BlockPos3 next = index + 2 < path.length() ? path.positions.get(index + 2) : null;
                StairMovement.descend(mc.theWorld, player, input, src, dst, next, stairWalkTicks++);
            }
            return;
        }

        // 朝目标方块中心转向移动
        double targetX = dst.x + 0.5;
        double targetZ = dst.z + 0.5;
        double dx = targetX - player.posX;
        double dz = targetZ - player.posZ;
        double horizDistSq = dx * dx + dz * dz;

        // 使用速度自适应到达半径检查当前步是否完成（门前压力板、门节点及穿门出口完整格均强制收紧至 0.18m 正中心，确保 100% 踩实踏板并一气呵成直穿至门外完整格中心，绝不在门洞半格内停步被门夹死，FIX-066）
        boolean isFinalNode = (index + 1 >= path.length() - 1);
        boolean exitingDoorway = isDoorOrGateTile(mc.theWorld, src.x, src.y, src.z);
        boolean nextIsDoor = (index + 2 < path.length())
                && isPressurePlateOrDoorTile(mc.theWorld,
                        path.positions.get(index + 2).x,
                        path.positions.get(index + 2).y,
                        path.positions.get(index + 2).z);
        double arrivalRad = exitingDoorway
                ? MobilityMath.RedstoneDoorPolicy.DOORWAY_EXIT_CLEAR_RADIUS
                : ((isPressurePlateOrDoorTile(mc.theWorld, dst.x, dst.y, dst.z) || nextIsDoor)
                        ? MobilityMath.RedstoneDoorPolicy.PRESSURE_PLATE_CENTER_RADIUS
                        : MobilityMath.computeSegmentArrivalRadius(path, index, horizSpeed, highSpeedMode));
        boolean yMatched = stableHeight && MobilityMath.isYMatchedForStep(feetY, feet.y, dst.y);
        if (horizDistSq <= arrivalRad * arrivalRad && yMatched && (!exactDestination || !isFinalNode || dst.equals(feet))) {
            index++;
            ticksOnStep = 0;
            if (index >= path.length() - 1 || hasReachedSafeRestingGoal(mc.theWorld, dst)) {
                finished = true;
                input.clearLookTarget();
            }
            return;
        }

        float desiredYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float desiredPitch = (move == MoveType.PILLAR_UP) ? -25.0F : 0.0F;
        if (move == MoveType.PILLAR_UP) {
            input.setLookTarget(new Rotation(desiredYaw, desiredPitch), RtsConfig.freeLook);
        } else {
            float[] smoothVis = MobilityMath.computeSmoothVisualLookAhead(
                    path, index, player.posX, feetY, player.posZ);
            float visYaw = (Math.abs(smoothVis[0]) < 1e-4F && path.length() <= index + 2) ? desiredYaw : smoothVis[0];
            input.setWalkLookTarget(
                    new Rotation(desiredYaw, desiredPitch),
                    new Rotation(visYaw, smoothVis[1]),
                    RtsConfig.freeLook);
        }
        boolean groundWalk = move.dy == 0 && player.onGround && !player.isInWater() && !player.isOnLadder();
        if (groundWalk && walkProgress.observe(index, tickNumber, Math.sqrt(horizDistSq), player.isCollidedHorizontally)) {
            blockedWalkingStep = true;
            failed = true;
            input.clearLookTarget();
            return;
        }
        input.setInput(Input.MOVE_FORWARD, true);

        // 在平直走廊与水平飞行段保持连续疾跑（仅在临近终点节点末尾时松开，
        // 绝不在每个 1 格中间节点断疾跑！穿戴高速护甲/饰品过弯或走在耕地上时自动限制疾跑。）
        boolean nearFarmland = mc.theWorld.getBlock(feet.x, feet.y - 1, feet.z) == Blocks.farmland
                || mc.theWorld.getBlock(dst.x, dst.y - 1, dst.z) == Blocks.farmland;
        boolean flatMove = (dst.y == src.y) && !player.isInWater() && !player.isOnLadder();
        boolean nearFinalStop = isFinalNode && horizDistSq < 0.36 * 0.36;
        if (RtsConfig.allowSprint && flatMove && !nearFinalStop && !nearFarmland
                && player.getFoodStats().getFoodLevel() > 6
                && shouldSprintSegment(path, index, highSpeedMode)) {
            input.setInput(Input.SPRINT, true);
        }

        // 仅在上行时起跳（dst.y > src.y 或深凹陷 > 0.58m；在下半砖或平地 2 格高墙前绝不起跳！）
        double landingY = InputOverrideHandler.resolveStandSurfaceY(mc.theWorld, dst.x, dst.y, dst.z);
        boolean stairs = mc.theWorld.getBlock(dst.x, dst.y - 1, dst.z) instanceof net.minecraft.block.BlockStairs;
        boolean needAscendJump = dst.y >= src.y && landingY - feetY > 0.1D && !nearFarmland;
        if (needAscendJump) {
            // 穿戴量子靴/高跳靴进行 1 格上行跳跃时绝不疾跑或开启加速（防止撞天花板！）
            if (mob.hasHighJumpBoots) {
                input.setInput(Input.SPRINT, false);
            }
            if (player.isInWater() || player.isOnLadder()) {
                input.setInput(Input.JUMP, true);
            } else if (player.onGround && tickNumber >= nextGroundJumpTick
                    && (move.dy != 1 || Math.abs(move.dx * player.motionZ - move.dz * player.motionX) <= 0.1D)
                    && MobilityMath.needsGroundJump(landingY - feetY, player.stepHeight, stairs,
                            player.isCollidedHorizontally, horizDistSq)) {
                input.setInput(Input.JUMP, true);
                nextGroundJumpTick = tickNumber + 10;
            } else if (allowFlight && mob.canJetpackFly && !player.onGround && feetY < dst.y - 0.05 && player.motionY < 0.12) {
                // 非创造喷气背包 / 高级纳米胸甲 / 直升机背包辅助飞上高处平台边缘
                input.setInput(Input.JUMP, true);
            }
        } else if (player.isInWater() && feetY < dst.y + 0.2) {
            input.setInput(Input.JUMP, true);
        }

        // 跨越空中沟壑时维持高度，并在悬停模式（CopterPack / 高级纳米 / 量子 / 创造飞行）下干净下降落地！
        if (allowFlight && mob.canFlyOrJetpack && !player.onGround) {
            if (feetY < dst.y - 0.10 || (feetY < dst.y + 0.12 && player.motionY < -0.08)) {
                input.setInput(Input.JUMP, true);
            } else if (feetY > dst.y + 0.28 && (mob.canCreativeFly || mob.isCopterPack || mob.isHoverMode)) {
                // 悬停模式会使玩家悬停在地面上方（例如 +0.5m），直到按下潜行键才会真正触地！
                input.setInput(Input.SNEAK, true);
                input.setInput(Input.SPRINT, false);
            }
        }
    }

    /**
     * Bug #12：使用一次性垫脚方块（泥土/圆石/脚手架）执行合规生存模式垂直垫高（{@link MoveType#PILLAR_UP}）
     * 以及悬空台阶/搭桥垫块（{@link MoveType#TRAVERSE}/{@link MoveType#ASCEND}）。
     */
    private boolean tryExecuteScaffoldPlacement(Minecraft mc, InputOverrideHandler input,
                                                BlockPos3 src, BlockPos3 dst, MoveType move) {
        EntityPlayerSP player = mc.thePlayer;
        if (player == null || mc.theWorld == null) return false;

        // 情况 1：原地垂直垫高（dst == src.up()，且无梯子或水）
        if (move == MoveType.PILLAR_UP && !player.isOnLadder() && !player.isInWater()) {
            Block atSrc = mc.theWorld.getBlock(src.x, src.y, src.z);
            boolean srcAlreadySolid = atSrc != null && !atSrc.isAir(mc.theWorld, src.x, src.y, src.z)
                    && atSrc.getMaterial().blocksMovement();
            if (srcAlreadySolid) {
                return false; // 已经成功垫高站上 dst！
            }
            int slot = findScaffoldSlotInInventory(mc);
            if (slot < 0) return false;
            if (!equipScaffoldSlot(mc, slot)) return true;

            // 起跳往脚下垫方块前，先在 src 上方水平居中
            double cx = src.x + 0.5;
            double cz = src.z + 0.5;
            double dx = cx - player.posX;
            double dz = cz - player.posZ;
            if (dx * dx + dz * dz > 0.14 * 0.14) {
                float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                input.setLookTarget(new Rotation(yaw, 0.0F), false);
                input.setInput(Input.MOVE_FORWARD, true);
                input.setInput(Input.SNEAK, true);
                return true;
            }
            // 垂直低头瞄准 src 下方方块的顶面，起跳并在脚底高于 src.y + 0.92 时右键放置
            input.setLookTarget(new Rotation(player.rotationYaw, 88.0F), false);
            input.setInput(Input.MOVE_FORWARD, false);
            input.setInput(Input.JUMP, true);
            double feetY = player.boundingBox != null ? player.boundingBox.minY : (player.posY - player.yOffset);
            if (feetY >= src.y + 0.92 && scaffoldCooldownTicks == 0) {
                net.minecraft.item.ItemStack held = player.inventory.getCurrentItem();
                if (held != null && held.getItem() instanceof net.minecraft.item.ItemBlock) {
                    net.minecraft.util.Vec3 hitVec = net.minecraft.util.Vec3.createVectorHelper(
                            src.x + 0.5, src.y, src.z + 0.5);
                    mc.playerController.onPlayerRightClick(player, mc.theWorld, held,
                            src.x, src.y - 1, src.z, 1, hitVec);
                    player.swingItem();
                    scaffoldCooldownTicks = 4;
                }
            }
            return true;
        }

        // 情况 2：当 dst 下方地板目前是空气或可替换方块时，在 dst.down() 处搭桥或垫出上行台阶
        if (move != MoveType.PILLAR_UP && move != MoveType.DOWNWARD
                && move != MoveType.FLIGHT_UP && move != MoveType.FLIGHT_DOWN
                && move != MoveType.ELEVATOR_UP && move != MoveType.ELEVATOR_DOWN
                && (dst.y == src.y || dst.y == src.y + 1)) {
            BlockPos3 floorPos = dst.down();
            Block fb = mc.theWorld.getBlock(floorPos.x, floorPos.y, floorPos.z);
            boolean floorSolid = fb != null && !fb.isAir(mc.theWorld, floorPos.x, floorPos.y, floorPos.z)
                    && fb.getMaterial().blocksMovement();
            if (floorSolid) return false;

            boolean stair = move.dy == 1;
            ProjectionManager.SupportAnchor anchor = null;
            boolean hasAnchor = false;
            net.minecraft.util.Vec3 eye = InputOverrideHandler.getEyePosition(player);
            for (ProjectionManager.SupportAnchor candidate :
                    ProjectionManager.findAllSupportFaces(mc.theWorld, floorPos, null)) {
                if (stair && (candidate.supportPos.y > floorPos.y || candidate.supportPos.equals(src))) continue;
                hasAnchor = true;
                if (stair) {
                    BlockPos3 pos = candidate.supportPos;
                    Rotation aim = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                            pos.x + 0.5 - candidate.fromTargetToSupport.offsetX * 0.5,
                            pos.y + 0.5 - candidate.fromTargetToSupport.offsetY * 0.5,
                            pos.z + 0.5 - candidate.fromTargetToSupport.offsetZ * 0.5);
                    net.minecraft.util.MovingObjectPosition hit = InputOverrideHandler.rayTraceFromPlayer(mc, aim,
                            mc.playerController.getBlockReachDistance());
                    if (hit == null || hit.blockX != pos.x || hit.blockY != pos.y || hit.blockZ != pos.z
                            || hit.sideHit != candidate.sideHit) continue;
                }
                anchor = candidate;
                break;
            }
            if (stair && hasAnchor && ++stairPlacementTicks > 10) {
                input.setInput(Input.MOVE_BACK, true);
                input.setInput(Input.SNEAK, true);
            }
            if (anchor == null) {
                if (stair && hasAnchor) {
                    input.setLookTarget(Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                            dst.x + 0.5, dst.y, dst.z + 0.5), false);
                }
                return stair && hasAnchor;
            }
            int slot = findScaffoldSlotInInventory(mc);
            if (slot < 0) return false;
            if (!equipScaffoldSlot(mc, slot)) return true;

            net.minecraft.util.Vec3 hitVec = net.minecraft.util.Vec3.createVectorHelper(
                    anchor.supportPos.x + 0.5 - anchor.fromTargetToSupport.offsetX * 0.5,
                    anchor.supportPos.y + 0.5 - anchor.fromTargetToSupport.offsetY * 0.5,
                    anchor.supportPos.z + 0.5 - anchor.fromTargetToSupport.offsetZ * 0.5);
            Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, hitVec.xCoord, hitVec.yCoord, hitVec.zCoord);
            input.setLookTarget(rot, false);
            input.setInput(Input.SNEAK, true);
            input.setInput(Input.MOVE_FORWARD, false);
            if (scaffoldCooldownTicks == 0 && (!stair || player.isSneaking())) {
                net.minecraft.item.ItemStack held = player.inventory.getCurrentItem();
                if (held != null && held.getItem() instanceof net.minecraft.item.ItemBlock) {
                    input.faceInteraction(player, rot);
                    mc.playerController.onPlayerRightClick(player, mc.theWorld, held,
                            anchor.supportPos.x, anchor.supportPos.y, anchor.supportPos.z, anchor.sideHit, hitVec);
                    player.swingItem();
                    scaffoldCooldownTicks = 4;
                }
            }
            return true;
        }
        return false;
    }

    private boolean equipScaffoldSlot(Minecraft mc, int invSlot) {
        if (invSlot < 9) {
            mc.thePlayer.inventory.currentItem = invSlot;
            mc.playerController.updateController();
            return true;
        }
        if (scaffoldCooldownTicks == 0) {
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc, invSlot, 8);
            scaffoldCooldownTicks = 3;
        }
        return false;
    }

    private static boolean isDoorOrGateTile(net.minecraft.world.World world, int x, int y, int z) {
        if (world == null) return false;
        Block b0 = world.getBlock(x, y, z);
        Block b1 = world.getBlock(x, y + 1, z);
        return b0 instanceof BlockDoor || b0 instanceof BlockFenceGate
                || b1 instanceof BlockDoor || b1 instanceof BlockFenceGate;
    }

    private static boolean isPressurePlateOrDoorTile(net.minecraft.world.World world, int x, int y, int z) {
        if (world == null) return false;
        if (isDoorOrGateTile(world, x, y, z)) {
            return true;
        }
        Block b0 = world.getBlock(x, y, z);
        return MinecraftWorldView.classifyRedstoneDoorTrigger(b0)
                == MobilityMath.RedstoneDoorPolicy.TriggerKind.PRESSURE_PLATE;
    }

    private static boolean isIronOrAlloyDoorBlock(Block b) {
        return b instanceof BlockDoor
                && (b == Blocks.iron_door || b.getMaterial() == net.minecraft.block.material.Material.iron);
    }

    private boolean tryOpenBlockingDoor(Minecraft mc, InputOverrideHandler input, BlockPos3 src, BlockPos3 dst) {
        if (plateWaitStepIndex != index) {
            plateWaitStepIndex = index;
            plateStandWaitTicks = 0;
        }
        EntityPlayerSP player = mc.thePlayer;
        BlockPos3[] check = {src, src.up(), dst, dst.up()};
        for (BlockPos3 p : check) {
            Block b = mc.theWorld.getBlock(p.x, p.y, p.z);
            int meta = mc.theWorld.getBlockMetadata(p.x, p.y, p.z);
            if (isIronOrAlloyDoorBlock(b)) {
                boolean isOpen = ((BlockDoor) b).func_150015_f(mc.theWorld, p.x, p.y, p.z);
                if (isOpen) {
                    continue;
                }
                int baseY = ((meta & 8) != 0) ? (p.y - 1) : p.y;
                int lowerMeta = mc.theWorld.getBlockMetadata(p.x, baseY, p.z);
                // 若玩家当前已在门方块格内但正朝无薄门板阻挡的一侧退步离开（无需穿过 0.1875 薄门板），直接放行！
                if (p.x == src.x && p.z == src.z
                        && !MobilityMath.RedstoneDoorPolicy.doesStepCrossClosedDoorSlab(
                                p.x, p.z, lowerMeta, player.posX, player.posZ, dst.x, dst.z)) {
                    continue;
                }
                // 根据门铰链朝向与玩家精确浮点坐标解析玩家实际位于薄门板的哪一侧（根治 0.1875 薄门板夹心死区，绝不隔门去寻路另一侧机关！）
                int[] playerSide = MobilityMath.RedstoneDoorPolicy.resolvePlayerSideOfClosedDoor(
                        p.x, p.z, lowerMeta, player.posX, player.posZ);
                BlockPos3 approachTile = new BlockPos3(p.x + playerSide[0], baseY, p.z + playerSide[1]);
                // 1. [FIX-066]：若玩家所在这一侧铺有压力板，强制将角色微调（或从门格夹心死区退后 ~0.6m）引导至本侧踏板正中心 (px+0.5, pz+0.5)，
                //    并在正中心驻留等待服务端同步门扇打开位（meta & 4），随后一气呵成直穿至门另一侧完整格中心！
                BlockPos3 platePos = findAccessibleApproachPressurePlate(mc.theWorld, p.x, baseY, p.z, approachTile);
                if (platePos != null && plateStandWaitTicks < 14) {
                    double pdx = (platePos.x + 0.5D) - player.posX;
                    double pdz = (platePos.z + 0.5D) - player.posZ;
                    double pDistSq = pdx * pdx + pdz * pdz;
                    ticksOnStep = Math.min(ticksOnStep, 15);
                    if (pDistSq > (MobilityMath.RedstoneDoorPolicy.PRESSURE_PLATE_CENTER_RADIUS
                            * MobilityMath.RedstoneDoorPolicy.PRESSURE_PLATE_CENTER_RADIUS)) {
                        float yaw = (float) Math.toDegrees(Math.atan2(-pdx, pdz));
                        input.setWalkLookTarget(new Rotation(yaw, 0.0F), new Rotation(yaw, 0.0F), RtsConfig.freeLook);
                        input.setInput(Input.MOVE_FORWARD, true);
                        return true;
                    }
                    if (MobilityMath.RedstoneDoorPolicy.shouldHoldOnPlateUntilDoorOpens(false, true, plateStandWaitTicks, 14)) {
                        plateStandWaitTicks++;
                        float faceDoorYaw = (float) Math.toDegrees(Math.atan2(
                                -((p.x + 0.5D) - player.posX), (p.z + 0.5D) - player.posZ));
                        input.setWalkLookTarget(new Rotation(faceDoorYaw, 0.0F), new Rotation(faceDoorYaw, 0.0F), RtsConfig.freeLook);
                        return true;
                    }
                }
                // 2. [FIX-066]：玩家所在侧无压力板（或压力板未生效）时，仅搜索玩家所在这一侧无遮挡可触及的按钮（优先，脉冲自动关门保洁净度）或拉杆并右键触发！
                if (doorClickCooldown > 0) {
                    ticksOnStep = Math.min(ticksOnStep, 15);
                    return true;
                }
                BlockPos3 bestTrigger = null;
                MobilityMath.RedstoneDoorPolicy.TriggerKind bestKind = MobilityMath.RedstoneDoorPolicy.TriggerKind.NONE;
                InputOverrideHandler.AimHit bestAim = null;
                int bestScore = Integer.MAX_VALUE;
                for (int ox = -1; ox <= 1; ox++) {
                    for (int oz = -1; oz <= 1; oz++) {
                        for (int oy = 0; oy <= 2; oy++) {
                            int tx = p.x + ox, ty = baseY + oy, tz = p.z + oz;
                            if (tx == p.x && tz == p.z && (ty == baseY || ty == baseY + 1)) continue;
                            MobilityMath.RedstoneDoorPolicy.TriggerKind kind =
                                    MinecraftWorldView.classifyRedstoneDoorTrigger(
                                            mc.theWorld.getBlock(tx, ty, tz));
                            if (kind != MobilityMath.RedstoneDoorPolicy.TriggerKind.BUTTON
                                    && kind != MobilityMath.RedstoneDoorPolicy.TriggerKind.LEVER) {
                                continue;
                            }
                            int tMeta = mc.theWorld.getBlockMetadata(tx, ty, tz);
                            if (!MobilityMath.RedstoneDoorPolicy.isTriggerAccessibleFromApproachSide(
                                    p.x, baseY, p.z, approachTile.x, baseY, approachTile.z, tx, ty, tz, kind, tMeta)) {
                                continue;
                            }
                            BlockPos3 candPos = new BlockPos3(tx, ty, tz);
                            InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, candPos);
                            if (aim == null) continue;
                            int sc = MobilityMath.RedstoneDoorPolicy.triggerPriorityScore(
                                    kind, candPos.distSq(player.posX, player.boundingBox.minY + 1.0D, player.posZ));
                            if (sc < bestScore) {
                                bestScore = sc;
                                bestTrigger = candPos;
                                bestKind = kind;
                                bestAim = aim;
                            }
                        }
                    }
                }
                if (bestTrigger != null && bestAim != null) {
                    HeadlessContainerHelper.markAutoNonGuiInteraction(800L);
                    input.setLookTarget(bestAim.rotation, false);
                    input.rightClickBlockNow(mc, bestAim);
                    if (bestKind == MobilityMath.RedstoneDoorPolicy.TriggerKind.LEVER) {
                        openedLeverToClose = bestTrigger;
                    }
                    doorClickCooldown = 10;
                    ticksOnStep = Math.min(ticksOnStep, 15);
                    return true;
                }
                continue;
            }
            if (doorClickCooldown > 0) continue;
            boolean handOpenableDoor = (b instanceof BlockDoor
                    && !((BlockDoor) b).func_150015_f(mc.theWorld, p.x, p.y, p.z));
            boolean closedGate = (b instanceof BlockFenceGate && !BlockFenceGate.isFenceGateOpen(meta));
            if (handOpenableDoor || closedGate) {
                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, p);
                if (aim != null) {
                    HeadlessContainerHelper.markAutoNonGuiInteraction(800L);
                    input.setLookTarget(aim.rotation, false);
                    input.rightClickBlockNow(mc, aim);
                    if (handOpenableDoor) {
                        openedDoorToClose = p;
                    }
                    doorClickCooldown = 8;
                    ticksOnStep = Math.min(ticksOnStep, 15);
                    return true;
                }
            }
        }
        return false;
    }

    private static BlockPos3 findAccessibleApproachPressurePlate(net.minecraft.world.World world,
                                                                 int doorX, int baseY, int doorZ,
                                                                 BlockPos3 approachTile) {
        if (world == null || approachTile == null) return null;
        if (MinecraftWorldView.classifyRedstoneDoorTrigger(
                world.getBlock(approachTile.x, baseY, approachTile.z))
                == MobilityMath.RedstoneDoorPolicy.TriggerKind.PRESSURE_PLATE
                && MobilityMath.RedstoneDoorPolicy.canTriggerPowerDoor(
                        doorX, baseY, doorZ, approachTile.x, baseY, approachTile.z,
                        MobilityMath.RedstoneDoorPolicy.TriggerKind.PRESSURE_PLATE, 0)) {
            return new BlockPos3(approachTile.x, baseY, approachTile.z);
        }
        return null;
    }

    private boolean tryBreakBlocking(Minecraft mc, InputOverrideHandler input, BlockPos3 src, BlockPos3 dst, MoveType move) {
        BlockPos3[] targets;
        if (move == MoveType.ASCEND_NORTH || move == MoveType.ASCEND_SOUTH
                || move == MoveType.ASCEND_EAST || move == MoveType.ASCEND_WEST) {
            targets = new BlockPos3[]{dst, src.up(2), dst.up()};
        } else if (move == MoveType.DOWNWARD) {
            targets = new BlockPos3[]{dst};
        } else if (move == MoveType.DESCEND_NORTH || move == MoveType.DESCEND_SOUTH
                || move == MoveType.DESCEND_EAST || move == MoveType.DESCEND_WEST) {
            BlockPos3 lip = new BlockPos3(dst.x, src.y - 1, dst.z);
            targets = new BlockPos3[]{lip.up(2), lip.up(), lip};
        } else {
            targets = new BlockPos3[]{dst.up(), dst};
        }

        boolean stair = isOnStairStep();
        boolean obstructed = false;
        for (BlockPos3 p : targets) {
            if (fallingBlocks.waiting(mc.theWorld, p)) {
                input.clearLookTarget();
                return true;
            }
            Block b = mc.theWorld.getBlock(p.x, p.y, p.z);
            boolean blocked = stair && worldView != null ? !worldView.canWalkThrough(p.x, p.y, p.z)
                    : b != null && b != Blocks.air && b.getMaterial().blocksMovement()
                            && !(b instanceof BlockDoor) && !(b instanceof BlockFenceGate);
            if (blocked) {
                if (worldView != null && !worldView.permitsPathBreak(p.x, p.y, p.z)) {
                    failed = blockedWalkingStep = true;
                    input.clearLookTarget();
                    return true;
                }
                obstructed = true;
                if ((stair && !allowBreak) || (worldView != null && (worldView.isDangerous(p.x, p.y, p.z)
                        || worldView.getBreakCostTicks(p.x, p.y, p.z) >= ActionCosts.COST_INF))) {
                    failed = blockedWalkingStep = true;
                    input.clearLookTarget();
                    return true;
                }
                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, p);
                if (aim != null) {
                    boolean miningArea = MiningManager.get().getMiner().isActive();
                    int slot = ToolSet1710.getBestHotbarSlot(mc.thePlayer, mc.theWorld, p.x, p.y, p.z, miningArea);
                    if (slot < 0) {
                        failed = blockedWalkingStep = true;
                        input.clearLookTarget();
                        return true;
                    }
                    if (mc.thePlayer.inventory.currentItem != slot) {
                        mc.thePlayer.inventory.currentItem = slot;
                        if (mc.playerController != null) {
                            mc.playerController.updateController();
                        }
                    }
                    fallingBlocks.beforeBreak(mc.theWorld, p);
                    input.aimToBreak(p, aim);
                    return true;
                }
                if (b instanceof net.minecraft.block.BlockFalling
                        || mc.theWorld.getBlock(p.x, p.y + 1, p.z) instanceof net.minecraft.block.BlockFalling) {
                    failed = blockedWalkingStep = true;
                    input.clearLookTarget();
                    return true;
                }
            }
        }
        if (stair && obstructed) {
            failed = blockedWalkingStep = true;
            input.clearLookTarget();
            return true;
        }
        return false;
    }

    private static double horizontalDistSq(EntityPlayerSP player, BlockPos3 pos) {
        double dx = (pos.x + 0.5) - player.posX;
        double dz = (pos.z + 0.5) - player.posZ;
        return dx * dx + dz * dz;
    }
}
