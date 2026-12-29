package com.rtsforeman.legacy.navigation;

import com.rtsforeman.legacy.FailureLog;
import com.rtsforeman.navigation.ForemanNavigation;
import com.rtsforeman.navigation.ForemanNavigation.Request;
import com.rtsforeman.legacy.workflow.WorkOrderGateRuntime;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.client.AutoInputGuard;
import com.rtsforeman.legacy.features.mining.MiningManager;
import com.rtsforeman.legacy.navigation.api.Goal;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.navigation.pathing.AStarPathFinder;
import com.rtsforeman.legacy.navigation.pathing.PathExecutor;
import com.rtsforeman.legacy.navigation.pathing.PathResult;
import com.rtsforeman.legacy.navigation.world.GtnhMobilityInspector;
import com.rtsforeman.legacy.navigation.world.MinecraftWorldView;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 客户端 1.7.10 导航引擎，负责协调后台 A* 搜索与逐 tick 移动控制。
 */
public final class NavigationEngine {
    public enum State {
        IDLE,
        CALCULATING,
        PATHING,
        ARRIVED,
        FAILED
    }

    private static final NavigationEngine INSTANCE = new NavigationEngine();

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gtnhrts-pathfinder");
        t.setDaemon(true);
        return t;
    });

    private final InputOverrideHandler input = new InputOverrideHandler();
    private AStarPathFinder.WalkArea walkArea;

    public void setWalkArea(AStarPathFinder.WalkArea area) {
        walkArea = area;
        updateWalkingMode(Minecraft.getMinecraft());
    }

    private void updateWalkingMode(Minecraft mc) {
        if (walkArea == null || mc == null || mc.thePlayer == null) {
            input.setWalkOnly(false);
            return;
        }
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        input.setWalkOnly(walkArea.contains(feet.x, feet.y, feet.z));
    }

    private final ForemanNavigation ownership = new ForemanNavigation();
    // A click may land between arrival/failure and the task consuming that result next tick.
    private record Outcome(State state, String reason, long failureTime) {}
    private Outcome pendingOutcome;
    private volatile Goal activeGoal;
    private BlockPos3 routeStart, searchStart;
    private String routeDestination = "";

    /** Remains available after a failed path releases its goal, until the next route. */
    public String routeDescription() {
        if (routeStart == null || routeDestination.isEmpty()) return "";
        return routeStart + " → " + routeDestination + (searches > 1
                ? com.rtsforeman.legacy.client.RtsI18n.zhEn(" · 已寻路 " + searches + " 次", " · " + searches + " searches") : "");
    }
    private long routeStarted;
    private int searches;
    private volatile AStarPathFinder inProgress;
    private volatile PathExecutor currentExecutor;
    private volatile State state = State.IDLE;
    private volatile String lastFailureReason = "";
    private volatile long lastFailureMs;

    public boolean hasRecentFailure() {
        return System.currentTimeMillis() - lastFailureMs < 20_000L;
    }
    private final PathRecovery recovery = new PathRecovery();
    private long clientTick;
    private boolean allowBreakForGoal;
    private boolean allowPlaceForGoal;
    private boolean allowTakeoffForGoal;
    private boolean flightRoute;
    private static final double TAKEOFF_HEIGHT = 1.0D;
    private int takeoffTicks;
    private double launchY;
    private BlockPos3 lastLaunch;
    private boolean takeoffAttempted;
    private int takeoffStartTick;
    private int lastFlightJumpPress;
    private boolean holdingFlightJump;
    private FlightStateTracker flightTracker = new FlightStateTracker();
    private EntityPlayerSP trackedPlayer;

    private NavigationEngine() {}

    public static NavigationEngine get() {
        return INSTANCE;
    }

    public InputOverrideHandler input() {
        return input;
    }

    public State getState() {
        return state;
    }

    public String getLastFailureReason() {
        return lastFailureReason;
    }

    public PathResult getCurrentPath() {
        PathExecutor exec = currentExecutor;
        return exec != null ? exec.getPath() : null;
    }

    public BlockPos3 getNextWaypoint() {
        PathExecutor exec = currentExecutor;
        if (exec == null) return null;
        if (exec.straightWalk()) return exec.getPath().dest();
        int next = exec.getIndex() + 1;
        return next < exec.getPath().length() ? exec.getPath().positions.get(next) : null;
    }

    public boolean straightWalk() {
        PathExecutor exec = currentExecutor;
        return exec != null && exec.straightWalk();
    }

    public int getCurrentPathIndex() {
        PathExecutor exec = currentExecutor;
        return exec != null ? exec.getIndex() : 0;
    }

    /** 只允许发起者撤销自己的目标，避免切换世界或刷新雷达时中断其它任务。 */
    public boolean ownsGoal(Goal goal) {
        return goal != null && activeGoal == goal;
    }

    public boolean isBusy() {
        return state == State.CALCULATING || state == State.PATHING;
    }

    public void setGoalAndPath(Goal goal) {
        setGoalAndPath(goal, RtsConfig.allowPathBreakBlocks, RtsConfig.allowPathPlaceBlocks);
    }

    public void setGoalAndPath(Goal goal, boolean allowBreak, boolean allowPlace) {
        setGoalAndPath(goal, allowBreak, allowPlace, true);
    }

    public void setGoalAndPath(Goal goal, boolean allowBreak, boolean allowPlace, boolean allowTakeoff) {
        if (ownership.playerControl()) return;
        start(new Request(goal, allowBreak, allowPlace, allowTakeoff));
    }

    public boolean playerControl() { return ownership.playerControl(); }
    public boolean commanding() { return ownership.commanding(); }

    /** Null destination reserves control for immediate interaction without starting a search. */
    public void command(Minecraft mc, Goal destination) {
        if (ownership.playerControl() && !ownership.sameSession(mc)) cancel();
        if (!ownership.playerControl()) {
            if (activeGoal != null) GtnhRtsMod.LOG.info("[ForemanNav] paused task {}", activeGoal);
            else if (state == State.ARRIVED || state == State.FAILED)
                pendingOutcome = new Outcome(state, lastFailureReason, lastFailureMs);
        }
        ownership.takeControl(mc, activeGoal == null ? null :
                new Request(activeGoal, allowBreakForGoal, allowPlaceForGoal, allowTakeoffForGoal));
        resetPath();
        if (destination != null) start(new Request(destination, false, false, true));
    }

    public void finishCommand() {
        if (!ownership.commanding()) return;
        resetPath();
        ownership.finishCommand();
    }

    /** Called once at START, before the work-order gate. No task tick can write input here. */
    public boolean tickPlayerControl(Minecraft mc) {
        if (!ownership.playerControl()) return false;
        if (!ownership.sameSession(mc)) {
            cancel();
            return true;
        }
        boolean moving = WorkOrderGateRuntime.movementOrJumpDown(mc);
        if (ownership.commanding()) {
            if (moving || mc.currentScreen != null || !mc.inGameHasFocus) finishCommand();
            else if (isBusy()) onClientTick();
            return true;
        }
        if (moving || mc.currentScreen != null || !ownership.mayResume()) return true;
        Request task = ownership.release();
        if (task != null) {
            GtnhRtsMod.LOG.info("[ForemanNav] replan task {} from {}", task.goal(),
                    InputOverrideHandler.getPlayerFeet(mc.thePlayer));
            start(task);
        } else if (pendingOutcome != null) {
            state = pendingOutcome.state();
            lastFailureReason = pendingOutcome.reason();
            lastFailureMs = pendingOutcome.failureTime();
            pendingOutcome = null;
        }
        return false;
    }

    private void start(Request request) {
        Goal goal = request.goal();
        boolean allowBreak = request.breakBlocks(), allowPlace = request.placeBlocks(), allowTakeoff = request.takeoff();
        if (goal == null) {
            resetPath();
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            resetPath();
            lastFailureReason = "Not in world";
            FailureLog.record(mc, "寻路", "goal=" + goal, lastFailureReason);
            state = State.FAILED;
            return;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (goal.isInGoal(feet)) {
            resetPath();
            state = State.ARRIVED;
            return;
        }
        updateWalkingMode(mc);
        if (allowTakeoffForGoal == allowTakeoff && Goals.shouldKeepActiveSearch(
                this.activeGoal, this.allowBreakForGoal, this.allowPlaceForGoal,
                isBusy(), goal, allowBreak, allowPlace)) {
            return;
        }

        resetPath();
        this.activeGoal = goal;
        routeStart = feet;
        routeDestination = String.valueOf(goal).replaceAll("Goal(?:PlaceBlock|GetToBlock|AdjacentBlock|Block|Near|XZ|Composite)", "");
        routeStarted = clientTick;
        searches = 0;
        FailureLog.event("开始寻路 from=" + feet + " to=" + goal);
        this.allowBreakForGoal = allowBreak;
        this.allowPlaceForGoal = allowPlace;
        this.allowTakeoffForGoal = allowTakeoff;
        flightRoute = observeFlight(mc);
        this.lastFailureReason = "";
        // Search on foot first. Flight is a fallback, not a precondition for planning.
        startPathCalculation(mc, feet, goal);
    }

    private boolean beginTakeoff(Minecraft mc) {
        EntityPlayerSP player = mc.thePlayer;
        if (!allowTakeoffForGoal || input.walkOnly() || !RtsConfig.autoTakeoff || takeoffAttempted || flightRoute || !player.onGround
                || player.ridingEntity != null || player.isOnLadder() || player.isInWater()
                || player.handleLavaMovement()
                || (com.rtsforeman.legacy.workflow.WorkflowGate.get().mode() != com.rtsforeman.legacy.workflow.WorkflowGate.Mode.ON
                        && AutoInputGuard.manualProductionMovement(mc))) return false;
        if (lastLaunch != null) return false;
        if (!player.capabilities.allowFlying && !GtnhMobilityInspector.inspect(player).canJetpackFly) return false;
        if (!mc.theWorld.getCollidingBoundingBoxes(player, player.boundingBox.addCoord(0, TAKEOFF_HEIGHT, 0)).isEmpty()) return false;

        if (inProgress != null) inProgress.cancel();
        inProgress = null;
        currentExecutor = null;
        input.stopAll(mc);
        takeoffAttempted = true;
        takeoffStartTick = player.ticksExisted;
        lastLaunch = InputOverrideHandler.getPlayerFeet(player);
        launchY = player.boundingBox.minY;
        takeoffTicks = 30;
        GtnhRtsMod.LOG.debug("[Takeoff] Starting @{} allowFlying={} chest={}", lastLaunch,
                player.capabilities.allowFlying, player.getCurrentArmor(2));
        state = State.CALCULATING;
        return true;
    }

    /** 仅在自动起飞和已确认的飞行路线中向装备转交寻路输入。 */
    public boolean controlsFlightInput() {
        return activeGoal != null && (takeoffTicks > 0 || flightRoute) && isBusy();
    }

    public void cancel() {
        pendingOutcome = null;
        if (ownership.playerControl()) ownership.release();
        resetPath();
    }

    private void resetPath() {
        takeoffTicks = 0;
        takeoffAttempted = false;
        holdingFlightJump = false;
        recovery.clear();
        activeGoal = null;
        AStarPathFinder pf = inProgress;
        if (pf != null) {
            pf.cancel();
            inProgress = null;
        }
        currentExecutor = null;
        state = State.IDLE;
        input.stopAll(Minecraft.getMinecraft());
    }

    private boolean observeFlight(Minecraft mc) {
        EntityPlayerSP player = mc.thePlayer;
        if (trackedPlayer != player) {
            trackedPlayer = player;
            lastLaunch = null;
            flightTracker = new FlightStateTracker();
        }
        boolean grounded = player.onGround || player.isInWater() || player.handleLavaMovement()
                || player.isOnLadder() || player.ridingEntity != null;
        GtnhMobilityInspector.MobilityProfile mobility = grounded ? null : GtnhMobilityInspector.inspect(player);
        boolean manualJump = !grounded && mc.inGameHasFocus && mc.currentScreen == null
                && AutoInputGuard.physicalBindingDown(mc.gameSettings.keyBindJump);
        return flightTracker.sample(player.ticksExisted, grounded, player.capabilities.isFlying,
                mobility != null && mobility.canJetpackFly, mobility != null && mobility.isHoverMode,
                manualJump || (RtsConfig.autoTakeoff && takeoffTicks > 0 && input.isForced(InputOverrideHandler.Input.JUMP)),
                input.isForced(InputOverrideHandler.Input.JUMP), player.motionY);
    }

    public void onClientTick() {
        clientTick++;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || mc.theWorld == null) {
            trackedPlayer = null;
            if (state != State.IDLE) {
                cancel();
            }
            return;
        }

        updateWalkingMode(mc);
        boolean flying = observeFlight(mc);
        if (!RtsConfig.autoTakeoff || (lastLaunch != null &&
                (Math.abs(mc.thePlayer.posX - (lastLaunch.x + 0.5D)) >= 2.5D ||
                 Math.abs(mc.thePlayer.posZ - (lastLaunch.z + 0.5D)) >= 2.5D))) {
            lastLaunch = null;
        }
        if (com.rtsforeman.legacy.workflow.WorkflowGate.get().mode() != com.rtsforeman.legacy.workflow.WorkflowGate.Mode.ON
                && AutoInputGuard.manualProductionMovement(mc)) {
            input.stopAll(mc);
            return;
        }

        if (activeGoal == null) {
            if (!MiningManager.get().getMiner().isActivelyBreakingBlock()) {
                input.tick(mc, false);
            }
            return;
        }

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!RtsConfig.autoTakeoff) takeoffAttempted = false;
        if (takeoffTicks > 0) {
            EntityPlayerSP player = mc.thePlayer;
            boolean clearOfGround = flying && player.boundingBox.minY >= launchY + TAKEOFF_HEIGHT;
            if (!clearOfGround && RtsConfig.autoTakeoff && --takeoffTicks > 0
                    && player.ridingEntity == null && !player.isInWater() && !player.handleLavaMovement()
                    && !player.isOnLadder() && (player.capabilities.allowFlying || GtnhMobilityInspector.inspect(player).canJetpackFly)) {
                int elapsed = player.ticksExisted - takeoffStartTick;
                input.setInput(InputOverrideHandler.Input.JUMP, TakeoffInput.jumpDown(elapsed, player.capabilities.isFlying));
                input.tick(mc, true);
                return;
            }
            GtnhRtsMod.LOG.debug("[Takeoff] Finished @{} airRoute={} nativeFlight={} heightGain={}",
                    feet, flying, player.capabilities.isFlying, player.boundingBox.minY - launchY);
            takeoffTicks = 0;
            flightRoute = flying;
            input.stopAll(mc);
            startPathCalculation(mc, feet, activeGoal);
            return;
        }
        if (flightRoute != flying) {
            takeoffTicks = 0;
            flightRoute = flying;
            currentExecutor = null;
            recovery.clear();
            input.stopAll(mc);
            startPathCalculation(mc, feet, activeGoal);
            return;
        }
        PathExecutor exec = currentExecutor;
        boolean stableHeight = flightRoute || mc.thePlayer.onGround
                || mc.thePlayer.isInWater() || mc.thePlayer.isOnLadder();
        if (stableHeight && (exec == null || !exec.isOnStairStep()) && (exec == null ? activeGoal.isInGoal(feet) : exec.hasReachedGoal(feet))) {
            currentExecutor = null;
            AStarPathFinder pf = inProgress;
            if (pf != null) {
                pf.cancel();
                inProgress = null;
            }
            activeGoal = null;
            state = State.ARRIVED;
            FailureLog.event("抵达 " + feet);
            takeoffTicks = 0;
            input.finishPath(mc);
            return;
        }

        if (exec != null) {
            int previousIndex = exec.getIndex();
            exec.tick(mc, input);
            if (exec.getIndex() > previousIndex) recovery.reachedWaypoint(feet);
            if (exec.isFinished()) {
                currentExecutor = null;
                if (activeGoal != null && !exec.hasReachedGoal(InputOverrideHandler.getPlayerFeet(mc.thePlayer))) {
                    // 已到达当前路径段末尾；计算下一段路径
                    startPathCalculation(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer), activeGoal);
                } else {
                    activeGoal = null;
                    state = State.ARRIVED;
                    FailureLog.event("抵达 " + feet);
                    input.finishPath(mc);
                    return;
                }
            } else if (exec.isFailed()) {
                FailureLog.event("路径执行受阻 feet=" + feet + " waypoint=" + exec.getIndex()
                        + "/" + exec.getPath().length() + " next=" + getNextWaypoint());
                currentExecutor = null;
                input.stopAll(mc);
                if (exec.hasBlockedWalkingStep()) {
                    int index = exec.getIndex();
                    recovery.rememberBlockedStep(exec.getPath().positions.get(index),
                            exec.getPath().positions.get(index + 1), clientTick);
                }
                if (recovery.exhaustedRetries(feet)) {
                    failSearch("Path execution stalled or deviated 3 times near " + feet);
                    return;
                }
                startPathCalculation(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer), activeGoal);
            }
        }

        // 推力式背包在等待空中路线时仍会下落；只在掉高度时补推力。
        if (exec == null && state == State.CALCULATING && flightRoute && RtsConfig.autoTakeoff) {
            input.setInput(InputOverrideHandler.Input.JUMP, !mc.thePlayer.capabilities.isFlying && mc.thePlayer.motionY < 0);
        }
        // A new jump edge within seven ticks toggles vanilla creative flight OFF.
        // Consecutive elevation steps can otherwise press, release and press in ~4 ticks.
        // Keep the deliberate takeoff double-tap above separate from in-flight corrections.
        if (flightRoute && mc.thePlayer.capabilities.isFlying && input.isForced(InputOverrideHandler.Input.JUMP)) {
            int now = mc.thePlayer.ticksExisted;
            if (!holdingFlightJump && now - lastFlightJumpPress >= 0 && now - lastFlightJumpPress < 8) {
                input.setInput(InputOverrideHandler.Input.JUMP, false);
            } else {
                if (!holdingFlightJump) lastFlightJumpPress = now;
                holdingFlightJump = true;
            }
        } else {
            holdingFlightJump = false;
        }
        input.tick(mc, state == State.PATHING || state == State.CALCULATING);
    }

    private void startPathCalculation(Minecraft mc, BlockPos3 start, Goal goal) {
        searchStart = start;
        if (++searches > 1) FailureLog.event("重算路径 #" + searches + " from=" + start + " to=" + goal);
        AStarPathFinder prev = inProgress;
        if (prev != null) {
            prev.cancel();
        }
        int chunkRadius = Math.max(8, (RtsConfig.stationScanRadius >> 4) + 2);
        boolean requireComplete = !ownership.commanding() && MiningManager.get().getMiner().isActive();
        if (requireComplete) chunkRadius = Math.max(chunkRadius, mc.gameSettings.renderDistanceChunks + 1);
        MinecraftWorldView worldView = MinecraftWorldView.capture(
                mc.theWorld, mc.thePlayer, chunkRadius, allowBreakForGoal, allowPlaceForGoal, flightRoute);
        worldView.setMiningBounds(MiningManager.get().getMiner().pathBreakBounds(start));
        AStarPathFinder finder = new AStarPathFinder(start, goal, worldView, walkArea);
        inProgress = finder;
        state = State.CALCULATING;

        long primaryMs = RtsConfig.pathPrimaryTimeoutMs;
        long failMs = RtsConfig.pathFailureTimeoutMs;

        Map<Long, Map<Long, Double>> blockedStepCosts = recovery.snapshot(clientTick);
        executor.execute(() -> {
            Optional<PathResult> result;
            try {
                result = finder.calculate(primaryMs, failMs, blockedStepCosts, requireComplete);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.error("automatic pathfinding threw exception", t);
                mc.func_152344_a(() -> {
                    if (inProgress == finder && activeGoal == goal) failSearch("Pathfinder error: " + t.getMessage(), t);
                });
                return;
            }
            mc.func_152344_a(() -> {
                // 与取消、换目标和逐 tick 执行在同一线程交接，迟到的结果不能重启旧路线。
                if (inProgress != finder || activeGoal != goal) return;
                // No complete walking route. Prefer taking off to marching into a dead end.
                // Keep a partial path if the player cannot fly or the launch column is blocked.
                if ((!result.isPresent() || !result.get().reachedGoal) && !flightRoute
                        && mc.thePlayer != null && mc.theWorld != null
                        && !goal.isInGoal(InputOverrideHandler.getPlayerFeet(mc.thePlayer))
                        && beginTakeoff(mc)) return;
                if (!result.isPresent()) {
                    failSearch("No valid path found to " + goal);
                    return;
                }
                inProgress = null;
                currentExecutor = new PathExecutor(result.get(), allowBreakForGoal, allowPlaceForGoal,
                        worldView.canFlyOrJetpack(), worldView, requireComplete);
                if (!flightRoute && walkArea == null && blockedStepCosts.isEmpty()) {
                    currentExecutor.tryStraightWalk(mc);
                }
                state = State.PATHING;
            });
        });
    }

    private void failSearch(String reason) {
        failSearch(reason, null);
    }

    private void failSearch(String reason, Throwable cause) {
        FailureLog.record(Minecraft.getMinecraft(), "寻路", "from=" + routeStart + " to=" + activeGoal
                + " lastSearchFrom=" + searchStart + " attempts=" + searches + " elapsedTicks=" + (clientTick - routeStarted)
                + " state=" + state + " break=" + allowBreakForGoal + " place=" + allowPlaceForGoal
                + " flight=" + flightRoute, reason, cause);
        inProgress = null;
        activeGoal = null;
        currentExecutor = null;
        input.stopAll(Minecraft.getMinecraft());
        lastFailureReason = reason;
        lastFailureMs = System.currentTimeMillis();
        state = State.FAILED;
    }

}
