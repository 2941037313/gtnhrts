package com.gtnhrts.navigation.pathing;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.features.mining.MiningManager;
import com.gtnhrts.features.mining.automation.LavaSafetyPlugger;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.api.Rotation;
import com.gtnhrts.navigation.control.InputOverrideHandler.Input;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.world.FallingBlockWait;
import com.gtnhrts.navigation.world.GtnhMobilityInspector;
import com.gtnhrts.navigation.world.MinecraftWorldView;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.world.BlockPos3;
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
    private final FlightMotion.Progress flightProgress = new FlightMotion.Progress();
    private double lastFlightY = Double.NaN;
    private int steadyTicks;
    private boolean passageAligned;
    private boolean descentStarted;
    private int collidedInFlight;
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
    private BlockPos3 continuationAim;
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
        // 途中也可能经过能点到控制器、却无法继续走向下一口的格子。
        this.exactDestination = exactDestination
                || path.goal instanceof Goals.VisibleStand stand && stand.preferDestination();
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

    /** 切回安全飞行时，已进入窄道就先平飞到出口，避免在上下管线之间突然停推或拉升。 */
    public boolean crossingPassage(EntityPlayerSP player) {
        if (!passageAligned || worldView == null || path.cruise == null || path.cruise.passage() == null) return false;
        int y = path.cruise.passage().floor();
        return FlightPlan.nearHazard(worldView, (int) Math.floor(player.posX), y, (int) Math.floor(player.posZ))
                || FlightPlan.nearHazard(worldView, (int) Math.floor(player.posX + player.motionX), y,
                        (int) Math.floor(player.posZ + player.motionZ));
    }

    public PathResult getPath() {
        return path;
    }

    public boolean isOnStairStep() {
        if (index >= path.moves.size()) return false;
        MoveType move = path.moves.get(index);
        return StairMovement.horizontalRiseOrDrop(move)
                && Math.abs(path.positions.get(index + 1).y - path.positions.get(index).y) == 1;
    }

    /** 上下台阶到位的这一刻就可执行下一步，不清空输入后原地等一刻。 */
    void advanceLanding(BlockPos3 feet, double feetY, boolean swimming, boolean grounded) {
        if (!isOnStairStep()) return;
        MoveType move = path.moves.get(index);
        // 跳到台阶上方不代表站稳。提前推进会在滑落后从低两格的位置追下一阶。
        if (move.dy > 0 && !grounded && !swimming) return;
        BlockPos3 dst = path.positions.get(index + 1);
        if (!StairMovement.atLanding(feet,dst,move.dx,move.dz)
                || move.dy < 0 && !swimming && feetY - dst.y >= .5) return;
        index++;
        ticksOnStep = breakTicksOnStep = 0;
        finished = index >= path.moves.size();
    }

    boolean lostStairSupport(BlockPos3 feet) {
        if (!isOnStairStep() || path.moves.get(index).dy <= 0 || feet.y >= path.positions.get(index).y)
            return false;
        failed = blockedWalkingStep = true;
        return true;
    }

    public int getIndex() {
        return index;
    }

    public boolean hasBlockedWalkingStep() {
        return blockedWalkingStep;
    }

    public PathExecutor afterTakeoff(BlockPos3 feet) {
        PathResult air = path.afterTakeoff;
        if (air == null) return null;
        // 起飞的惯性也可能带过前几个横向节点。只在确实位于已检查的路线时续接。
        int limit = Math.min(air.length() - 1, air.cruise == null ? 4 : Math.max(4, air.cruise.first()));
        for (int i = 0; i <= limit; i++) {
            if (!feet.equals(air.positions.get(i))) continue;
            var next = new PathExecutor(air, allowBreak, allowPlace, true, worldView, exactDestination);
            next.index = i;
            return next;
        }
        return null;
    }

    /** 只沿起飞点上方已经算好的平飞方向带入横向速度；竖井里继续直升。 */
    public BlockPos3 launchAim() {
        var air = path.afterTakeoff;
        if (air == null || air.length() < 2) return null;
        var next = air.positions.get(1);
        return next.y == air.start().y ? next : null;
    }

    public void prepareContinuation(PathResult next) {
        continuationAim = path.forwardAim(next);
    }

    public boolean atJoin(BlockPos3 feet) {
        return path.atJoin(feet, continuationAim != null);
    }

    BlockPos3 advanceStraight(double x, int y, double z) {
        index = Math.max(index, path.cruise.progress(path,x,y,z));
        return continuationAim != null && path.moves.size() - index <= 24 ? continuationAim : path.dest();
    }

    public boolean hasReachedGoal(BlockPos3 feet) {
        return hasReachedGoal(worldView, feet);
    }

    public boolean hasReachedGoal(com.gtnhrts.navigation.api.Goal.StopView view, BlockPos3 feet) {
        return (!exactDestination || path.dest().equals(feet)) && path.goal.canStopAt(view, feet);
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
        tick(mc, input, null);
    }

    public void tick(Minecraft mc, InputOverrideHandler input, AStarPathFinder.WalkArea walkArea) {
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
        boolean grounded = InputOverrideHandler.grounded(player);
        boolean stableHeight = allowFlight || grounded || player.isInWater() || player.isOnLadder();
        if (stableHeight && !isOnStairStep() && (hasReachedGoal(MinecraftWorldView.liveStops(mc.theWorld), feet)
                || !path.reachedGoal && path.transition == PathResult.Transition.NONE && path.dest().equals(feet))) {
            finished = true;
            input.clearLookTarget();
            return;
        }

        GtnhMobilityInspector.MobilityProfile mob = GtnhMobilityInspector.inspect(player);
        double horizSpeed = Math.hypot(player.motionX, player.motionZ);
        boolean highSpeedMode = mob.hasHighSpeed || horizSpeed > 0.36;
        double feetY = player.boundingBox.minY;
        // 每刻清键后先恢复游泳输入，换节点、上岸和等待开门时也不能断一刻。
        boolean swimming = InputOverrideHandler.swimming(player, feet);
        input.setSwimming(swimming);
        // 等待异步路线时可能已浮过多个节点，不能再往下追旧水层。
        while (index < path.moves.size() && path.moves.get(index) == MoveType.SWIM_UP
                && feet.y >= path.positions.get(index + 1).y
                && feet.x == path.positions.get(index + 1).x && feet.z == path.positions.get(index + 1).z) {
            index++;
            ticksOnStep = 0;
        }
        if (index >= path.moves.size()) {
            finished = true;
            input.clearLookTarget();
            return;
        }
        boolean airborne = allowFlight && mob.canFlyOrJetpack && (!grounded || mob.isHoverMode && !player.onGround)
                && !player.isInWater() && !player.isOnLadder();
        int flightEnd = index + 1;
        if (!allowFlight && path.cruise != null && grounded && !swimming) {
            runStraight(player, input, feet);
            return;
        }
        if (airborne && path.cruise != null) {
            cruise(mc, player, input, mob, feet);
            return;
        }
        if (airborne) {
            FlightPath.Clearance space = (x, y, z) -> (walkArea == null || !walkArea.contains(x, y, z))
                    && flightSpace(mc, x, y, z, feetY - feet.y);
            flightEnd = FlightPath.target(path, index, horizSpeed, space);
            int reached = FlightPath.progress(path, index, flightEnd, player.posX, feet.y, player.posZ,
                    player.motionX, player.motionZ);
            if (reached > index) {
                index = reached;
                ticksOnStep = 0;
                if (index == path.moves.size()) {
                    finished = true;
                    input.clearLookTarget();
                    return;
                }
                if (index == flightEnd) flightEnd = FlightPath.target(path, index, horizSpeed, space);
            }
        }

        // 若玩家已到达或在平坦直线/45 度斜线上提前越过中间点，则推进下标（绝不跨越 >=90 度转角，严禁跳过门前压力板、闭合门节点或穿门出口完整格，FIX-066）
        int maxLookAhead = airborne ? index : MobilityMath.maxSafeLookAheadIndex(path, index);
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
            if (stableHeight && (lookAhead < path.length() - 1 || node.equals(feet))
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

        advanceLanding(feet, feetY, player.isInWater(), grounded || player.isOnLadder());
        if (finished) {
            input.clearLookTarget();
            return;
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
        if (lostStairSupport(feet)) {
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

        if (move == MoveType.SWIM_UP) {
            // 垂直游动无需前进或转头。水被抽走、头顶被封或被水流冲出原列后重新寻路。
            if (++ticksOnStep > STEP_TIMEOUT_TICKS || !swimming || feet.x != src.x || feet.z != src.z
                    || mc.theWorld.getBlock(dst.x, dst.y, dst.z).getMaterial() != net.minecraft.block.material.Material.water
                    || !InputOverrideHandler.isPassableStandSpace(mc.theWorld, dst.x, dst.y + 1, dst.z)) {
                failed = true;
            }
            input.clearLookTarget();
            return;
        }

        // 第 8 项：每当挖掘或打通隧道时执行瞬时堵岩浆安全检查！
        if (allowBreak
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

        if (airborne && move.dy == 0 && player.isCollidedHorizontally) collidedInFlight++;
        else collidedInFlight = 0;
        if (airborne && (collidedInFlight >= 4 || flightProgress.stuck(index, Math.sqrt(distDstSq)))) {
            failed = blockedWalkingStep = true;
            input.clearLookTarget();
            return;
        }

        // 飞行只使用真实的升降输入，不能靠走出悬崖边来改变高度。
        if (move == MoveType.FLIGHT_UP || move == MoveType.FLIGHT_DOWN) {
            ticksOnStep++;
            if (ticksOnStep > FLIGHT_STEP_TIMEOUT_TICKS || !allowFlight || !mob.canFlyOrJetpack) {
                failed = true;
                input.clearLookTarget();
                return;
            }
            steerFlight(player, input, path.positions.get(flightEnd), mob, true);
            return;
        }

        ticksOnStep++;
        if (ticksOnStep > STEP_TIMEOUT_TICKS) {
            blockedWalkingStep = walkProgress.wasWalking(index, tickNumber)
                    || !allowFlight && (move.dx != 0 || move.dz != 0);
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
        if (!airborne && !stair && !swimming
                && mc.theWorld.getBlock(dst.x, dst.y, dst.z).getMaterial() != net.minecraft.block.material.Material.water
                && allowPlace
                && tryExecuteScaffoldPlacement(mc, input, src, dst, move)) {
            return;
        }

        // 检查当前或目标位置脚部/头部是否存在关闭的可手开木门/栅栏门，并合规右键打开
        if (tryOpenBlockingDoor(mc, input, src, dst)) {
            return;
        }

        // 全局默认值已在下达目标时解析，不能覆盖盘点等任务显式禁止破坏地形的要求。
        if ((stair || allowBreak) && tryBreakBlocking(mc, input, src, dst, move)) {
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
                        failed = blockedWalkingStep = true;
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

        if (airborne) {
            steerFlight(player, input, path.positions.get(flightEnd), mob, move.dy != 0);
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
        if (horizDistSq <= arrivalRad * arrivalRad && yMatched && (!isFinalNode || dst.equals(feet))) {
            index++;
            ticksOnStep = 0;
            if (index >= path.length() - 1) {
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

        // 在平直走廊保持连续疾跑（仅在临近终点节点末尾时松开，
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
        if (needAscendJump && !swimming) {
            // 穿戴量子靴/高跳靴进行 1 格上行跳跃时绝不疾跑或开启加速（防止撞天花板！）
            if (mob.hasHighJumpBoots) {
                input.setInput(Input.SPRINT, false);
            }
            if (player.isOnLadder()) {
                input.setInput(Input.JUMP, true);
            } else if (player.onGround && tickNumber >= nextGroundJumpTick
                    && (move.dy != 1 || Math.abs(move.dx * player.motionZ - move.dz * player.motionX) <= 0.1D)
                    && MobilityMath.needsGroundJump(landingY - feetY, player.stepHeight, stairs,
                            player.isCollidedHorizontally, horizDistSq)) {
                input.setInput(Input.JUMP, true);
                nextGroundJumpTick = tickNumber + 10;
            }
        }
    }

    /** 已逐格验证的平地直线，按投影推进，可在一刻中跨过多个格点。 */
    private void runStraight(EntityPlayerSP player, InputOverrideHandler input, BlockPos3 feet) {
        var dest = advanceStraight(player.posX,feet.y,player.posZ);
        double dx = dest.x + .5 - player.posX, dz = dest.z + .5 - player.posZ;
        double remaining = Math.hypot(dx,dz);
        if (feet.y != dest.y || walkProgress.observe(index,tickNumber,remaining,player.isCollidedHorizontally)) {
            failed = blockedWalkingStep = true;
            input.clearLookTarget();
            return;
        }
        int end = Math.min(index + 3, path.moves.size());
        for (int i = index + 1; i <= end; i++) {
            var p = path.positions.get(i);
            if (!worldView.isPlainFloor(p.x,p.y,p.z)) {
                failed = blockedWalkingStep = true;
                input.clearLookTarget();
                return;
            }
        }
        if (!player.onGround) {
            // 悬停贴地时依然按空中阻力滑行，地面摩擦的停车距离会算得太短。
            steerHorizontal(player, input, dx, dz, true);
            return;
        }
        double along = (dx * player.motionX + dz * player.motionZ) / Math.max(remaining,.001);
        float forward = WalkProgress.throttle(remaining,along);
        input.setGroundMovement((float) Math.toDegrees(Math.atan2(-dx,dz)), forward, RtsConfig.allowSprint);
    }

    /** 超净间虚灵玻璃等按实际玩家碰撞判断，不能仅凭方块名推断能否穿过。 */
    private static boolean flightSpace(Minecraft mc, int x, int y, int z, double offset) {
        var world = mc.theWorld;
        var player = mc.thePlayer;
        double height = player.boundingBox.maxY - player.boundingBox.minY;
        if (!InputOverrideHandler.safeFlightFloor(world, x, y, z)) return false;
        boolean glass = false;
        for (int layer = 0; layer < Math.max(2, Math.ceil(offset + height)); layer++) {
            if (world.isAirBlock(x, y + layer, z)) continue;
            if (!MinecraftWorldView.uprightPassage(world,x,y+layer,z)) return false;
            glass = true;
        }
        if (!glass) return true;
        var box = player.boundingBox.getOffsetBoundingBox(x + .5 - player.posX,
                y + offset - player.boundingBox.minY, z + .5 - player.posZ);
        // 上一刻的下降键在检查时仍会让这面玻璃产生碰撞。进入前会松开潜行。
        return player.isSneaking() || world.getCollidingBoundingBoxes(player, box).isEmpty();
    }

    /** 用真实航向操纵直达段。格点只用于进度、碰撞复查和显示，不在正交/斜向交替处刹车。 */
    private void cruise(Minecraft mc, EntityPlayerSP player, InputOverrideHandler input,
                        GtnhMobilityInspector.MobilityProfile mob, BlockPos3 feet) {
        var line = path.cruise;
        BlockPos3 dest = advanceStraight(player.posX,feet.y,player.posZ);
        int level = path.positions.get(line.first()).y;
        double dx = dest.x + .5 - player.posX, dz = dest.z + .5 - player.posZ;
        double distance = Math.hypot(dx,dz);
        double speed = Math.hypot(player.motionX,player.motionZ);
        boolean descending = (line.descentClear() || index >= line.last())
                && FlightMotion.descending(descentStarted, line.descentClear(), dx,dz,player.motionX,player.motionZ);
        descentStarted |= descending;
        var passage = descentStarted ? null : line.passage();
        double base = player.boundingBox.minY;
        double body = player.boundingBox.maxY - base;
        double dy = passage == null ? (descentStarted ? dest.y : level) + FlightMotion.HEIGHT_OFFSET - base
                : passage.middle(body) - base;
        if (descentStarted && !descending) dy = 0;
        boolean hover = mob.isHoverMode || mob.isCopterPack;
        double measured = Double.isFinite(lastFlightY) ? base - lastFlightY : player.motionY;
        lastFlightY = base;
        boolean nativeFlight = player.capabilities.isFlying;
        if (passage != null && (!passageAligned
                || !passage.canCoast(base, body, player.motionY, measured, nativeFlight, hover))) {
            var decision = passage.entry(base, body, player.motionY, measured, nativeFlight, hover);
            if (decision == FlightPassage.Entry.DETOUR && speed < .04) {
                // 把不可能稳住的直线交回 A*，不要反复撞同一个入口。
                failed = blockedWalkingStep = true;
                input.clearLookTarget();
                return;
            }
            steadyTicks = decision == FlightPassage.Entry.READY ? steadyTicks + 1 : 0;
            passageAligned = steadyTicks >= (passage.tight() ? 2 : 1);
        }
        if (passage != null && !nativeFlight && !hover) {
            // 脉冲式背包上升时仍在加速，提前松键，尽量让上下起伏分布在中线两侧。
            dy -= .15;
        }
        if (flightProgress.stuck(index,Math.hypot(distance,dy)) || player.isCollidedHorizontally && ticksOnStep++ > 3) {
            failed = blockedWalkingStep = true;
            input.clearLookTarget();
            return;
        }
        // 计划后新放置的方块仍会阻挡飞行。提前检查即将进入的几格，避免直线冲进障碍。
        int next = Math.max(line.first(), index);
        int end = Math.min(line.last(), next + 2 + (int) (speed * 4));
        for (int i = next; i <= end; i++) {
            var p = path.positions.get(i);
            double offset = passage == null ? FlightMotion.HEIGHT_OFFSET : passage.middle(body) - level;
            if (!flightSpace(mc,p.x,p.y,p.z,offset)
                    || passage != null && !passage.tight() && !mc.theWorld.isAirBlock(p.x,p.y+2,p.z)) {
                failed = blockedWalkingStep = true;
                input.clearLookTarget();
                return;
            }
        }
        // 非悬停背包会随喷射小幅升降。空旷处持续向前，接近墙或禁飞区则先达到通行高度。
        boolean rising = !descentStarted && feet.y < level;
        if (passage != null && !passageAligned || rising && !line.riseClear()) {
            steerHorizontal(player, input, 0,0,false);
        } else {
            steerHorizontal(player,input,dx,dz,!descentStarted);
        }
        if (passage != null && passage.tight() && !nativeFlight && hover) {
            // 悬停背包一次升降可能超过整段可用余量。能稳住就松键，不再尝试微调到正中。
            boolean adjust = !passage.releaseHover(base, body, measured);
            input.setInput(Input.JUMP, adjust && dy > 0);
            input.setInput(Input.SNEAK, adjust && dy < 0);
        } else {
            applyLift(player,input,mob,dy,false);
        }
    }

    private void steerFlight(EntityPlayerSP player, InputOverrideHandler input, BlockPos3 dst,
                                    GtnhMobilityInspector.MobilityProfile mob, boolean vertical) {
        double dx = dst.x + 0.5 - player.posX, dz = dst.z + 0.5 - player.posZ;
        double dy = dst.y + FlightMotion.HEIGHT_OFFSET - player.boundingBox.minY;
        // 先回到通道高度再水平前进。下降前先收住横向惯性，防止撞上井沿。
        if (!vertical && MobilityMath.computeFeetBlockY(player.boundingBox.minY, false) != dst.y) dx = dz = 0;
        descentStarted = vertical && dy < 0
                && FlightMotion.descending(descentStarted, false, dx, dz, player.motionX, player.motionZ);
        if (vertical && dy < 0 && !descentStarted) dy = 0;
        steerHorizontal(player, input, dx, dz, !vertical && Math.abs(dy) < 0.55 && !player.isCollidedHorizontally);
        applyLift(player, input, mob, dy, false);
    }

    public static void steerHorizontal(EntityPlayerSP player, InputOverrideHandler input, double dx, double dz,
                                       boolean cruise) {
        // 原版飞行覆盖 jumpMovementFactor，推力装备则仍使用玩家当前的空中移动系数。
        double acceleration = player.capabilities.isFlying ? player.capabilities.getFlySpeed() : player.jumpMovementFactor;
        var motion = FlightMotion.horizontal(dx, dz, player.motionX, player.motionZ, acceleration,
                cruise && RtsConfig.allowSprint);
        input.setFlightMovement(motion);
    }

    public static void applyLift(EntityPlayerSP player, InputOverrideHandler input,
                                 GtnhMobilityInspector.MobilityProfile mob, double dy, boolean landing) {
        // 没有声明悬停开关的背包也可能稳定滞空，此时只松开上升键无法下降。
        boolean canDescend = player.capabilities.isFlying || mob.isCopterPack || mob.isHoverMode
                || mob.canJetpackFly && Math.abs(player.motionY) < 0.05;
        FlightMotion.Lift lift = player.capabilities.isFlying ? FlightMotion.nativeLift(dy, player.motionY, landing)
                : FlightMotion.vertical(dy, player.motionY, canDescend, landing);
        if (lift == FlightMotion.Lift.DESCEND && crossingGlass(player)) lift = FlightMotion.Lift.COAST;
        input.setInput(Input.JUMP, lift == FlightMotion.Lift.ASCEND);
        input.setInput(Input.SNEAK, lift == FlightMotion.Lift.DESCEND);
        if (lift == FlightMotion.Lift.DESCEND) input.setInput(Input.SPRINT, false);
    }

    /** 按潜行会把超凡玻璃变成实体墙。按玩家当前及下一刻身体范围检查，完全通过后再下降。 */
    private static boolean crossingGlass(EntityPlayerSP player) {
        if (player.worldObj == null || player.boundingBox == null) return false;
        var box = player.boundingBox.addCoord(player.motionX, 0, player.motionZ);
        for (int x = (int) Math.floor(box.minX); x < box.maxX; x++)
            for (int z = (int) Math.floor(box.minZ); z < box.maxZ; z++)
                for (int y = (int) Math.floor(box.minY); y < box.maxY; y++)
                    if (MinecraftWorldView.uprightPassage(player.worldObj, x, y, z)) return true;
        return false;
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
            if (MinecraftWorldView.etherealGlass(b)) continue;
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
                    int slot = miningArea
                            ? ToolSet1710.getMiningHotbarSlot(mc.thePlayer, mc.theWorld, p.x, p.y, p.z)
                            : ToolSet1710.getBestHotbarSlot(mc.thePlayer, mc.theWorld, p.x, p.y, p.z);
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
                    if (miningArea) input.aimToMine(p, aim, mc.thePlayer);
                    else input.aimToBreak(p, aim);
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
