package com.gtnhrts.navigation;

import com.gtnhrts.FailureLog;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.features.mining.MiningManager;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.pathing.AStarPathFinder;
import com.gtnhrts.navigation.pathing.FlightMotion;
import com.gtnhrts.navigation.pathing.FlightPlan;
import com.gtnhrts.navigation.pathing.PathExecutor;
import com.gtnhrts.navigation.pathing.PathResult;
import com.gtnhrts.navigation.world.GtnhMobilityInspector;
import com.gtnhrts.navigation.world.MinecraftWorldView;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;

import java.util.List;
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
        if (walkArea != area) discardContinuation();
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

    private volatile Goal activeGoal;
    private BlockPos3 routeStart, searchStart;
    private String routeDestination = "";

    /** Remains available after a failed path releases its goal, until the next route. */
    public String routeDescription() {
        if (routeStart == null || routeDestination.isEmpty()) return "";
        return routeStart + " → " + routeDestination + (searches > 1
                ? com.gtnhrts.client.RtsI18n.zhEn(" · 已寻路 " + searches + " 次", " · " + searches + " searches") : "");
    }
    private long routeStarted;
    private int searches, continuedSegments;
    private volatile AStarPathFinder inProgress;
    private volatile PathExecutor currentExecutor;
    // 续段只在客户端线程交接。预取期间不改变 PATHING 或松开移动键。
    private AStarPathFinder lookAhead;
    private PathExecutor continuation;
    private long nextLookAheadTick;
    private volatile State state = State.IDLE;
    private volatile String lastFailureReason = "";
    private volatile long lastFailureMs;

    public boolean hasRecentFailure() {
        return System.currentTimeMillis() - lastFailureMs < 20_000L;
    }
    private volatile BlockPos3 lastEndpoint;
    private volatile boolean noPath;
    private final PathRecovery recovery = new PathRecovery();
    private long clientTick;
    private boolean allowBreakForGoal;
    private boolean allowPlaceForGoal;
    private boolean allowTakeoffForGoal;
    private boolean requestLanding;
    private boolean flightRoute;
    private static final double TAKEOFF_HEIGHT = 1.0D;
    private int takeoffTicks;
    private int confirmingTicks;
    private int settleTicks;
    private boolean manualOverride;
    private double launchY;
    private BlockPos3 lastLaunch;
    private boolean triedAnotherLaunchSite;
    private boolean takeoffFailed;
    private MovementStrategy routeStrategy;
    private FlightSafety routeSafety;
    private List<FlightZone> routeZones = List.of();
    private boolean mustLand;
    private boolean walkFallback;

    static boolean retryOnFoot(boolean flying, boolean landing, boolean alreadyTried) {
        return flying && !landing && !alreadyTried;
    }
    private int takeoffStartTick;
    private FlightStateTracker flightTracker = new FlightStateTracker();
    private TakeoffInput.InFlightJump inFlightJump = new TakeoffInput.InFlightJump();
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

    /** 实际到达的脚下格，或执行卡住的完整路径终点。分段路径不能代表最终站位。 */
    public BlockPos3 getLastEndpoint() {
        return lastEndpoint;
    }

    public boolean failedToFindPath() {
        return noPath;
    }

    public PathResult getCurrentPath() {
        PathExecutor exec = currentExecutor;
        return exec != null ? exec.getPath() : null;
    }

    public BlockPos3 getNextWaypoint() {
        PathExecutor exec = currentExecutor;
        if (exec == null) return null;
        int next = exec.getIndex() + 1;
        return next < exec.getPath().length() ? exec.getPath().positions.get(next) : null;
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
        setGoalAndPath(goal, allowBreak, allowPlace, allowTakeoff, allowTakeoff && RtsConfig.movementStrategy.canTakeOff());
    }

    private boolean approach;
    private BlockPos3 blockedStart;
    private long blockedAt;
    private String blockedGoal;
    private int blockedAttempts;

    /** 交互动作负责最终结果。首次计算也可能立即失败，必须先标记归属再开始寻路。 */
    public void approach(Goal goal) {
        approach(goal, RtsConfig.allowPathBreakBlocks, RtsConfig.allowPathPlaceBlocks);
    }

    public void approach(Goal goal, boolean allowBreak, boolean allowPlace) {
        approach(goal, allowBreak, allowPlace, RtsConfig.movementStrategy.canTakeOff());
    }

    public void approach(Goal goal, boolean allowBreak, boolean allowPlace, boolean land) {
        startRoute(goal, allowBreak, allowPlace, true, land, true);
    }

    /** 手动要求落地不授予起飞权限，要求悬停也不会在目标正下方强制落地。 */
    public void setGoalAndPath(Goal goal, boolean allowBreak, boolean allowPlace, boolean allowTakeoff,
                               boolean requestLanding) {
        startRoute(goal, allowBreak, allowPlace, allowTakeoff, requestLanding, false);
    }

    private void startRoute(Goal goal, boolean allowBreak, boolean allowPlace, boolean allowTakeoff,
                            boolean requestLanding, boolean taskRoute) {
        if (goal == null) {
            cancel();
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            cancel();
            lastFailureReason = "Not in world";
            if (taskRoute) FailureLog.event("寻路中断 " + goal + " " + lastFailureReason);
            else FailureLog.record(mc, "寻路", "goal=" + goal, lastFailureReason);
            state = State.FAILED;
            return;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (goal.canFinishAt(MinecraftWorldView.liveStops(mc.theWorld), feet, mc.thePlayer.onGround)
                && (InputOverrideHandler.grounded(mc.thePlayer) || mc.thePlayer.isInWater() || mc.thePlayer.isOnLadder())) {
            cancel();
            lastEndpoint = feet;
            state = State.ARRIVED;
            return;
        }
        updateWalkingMode(mc);
        if (approach == taskRoute && allowTakeoffForGoal == allowTakeoff && this.requestLanding == requestLanding
                && Goals.shouldKeepActiveSearch(
                this.activeGoal, this.allowBreakForGoal, this.allowPlaceForGoal,
                isBusy(), goal, allowBreak, allowPlace)) {
            return;
        }

        cancel();
        this.activeGoal = goal;
        approach = taskRoute;
        routeStart = feet;
        routeDestination = String.valueOf(goal).replaceAll("Goal(?:PlaceBlock|GetToBlock|AdjacentBlock|Block|Near|XZ|Composite)", "");
        routeStarted = clientTick;
        searches = continuedSegments = 0;
        FailureLog.event("开始寻路 from=" + feet + " to=" + goal);
        this.allowBreakForGoal = allowBreak;
        this.allowPlaceForGoal = allowPlace;
        this.allowTakeoffForGoal = allowTakeoff;
        this.requestLanding = requestLanding;
        StorageAccessConfig.get().ensureLoadedCurrent();
        routeStrategy = RtsConfig.movementStrategy;
        routeSafety = RtsConfig.flightSafety;
        routeZones = StorageAccessConfig.get().flightZones();
        flightRoute = isActuallyFlying(mc);
        this.lastFailureReason = "";
        if (!flightRoute && flightTracker.pending() && !input.walkOnly()) {
            // 热键下单可能是客户端第一次采到悬停。不要让后台地面搜索抢先宣告失败。
            confirmingTicks = 4;
            state = State.CALCULATING;
        } else {
            startPathCalculation(mc, feet, goal, "首次规划");
        }
    }

    public boolean isActuallyFlying(Minecraft mc) {
        return mc != null && mc.theWorld != null && mc.thePlayer != null && observeFlight(mc);
    }

    /** 开箱或放置前，先检查本次移动是否有机会到达没有底板的视线位置。 */
    public boolean canUseFlightVantages(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || input.walkOnly()
                || !RtsConfig.movementStrategy.canTakeOff()) return false;
        StorageAccessConfig.get().ensureLoadedCurrent();
        return isActuallyFlying(mc) || flightTracker.pending() || takeoffTicks > 0 || flightEquipment(mc.thePlayer);
    }

    /** 用于站位和俯视目标选择，不能把禁飞格当成可悬停的候选。 */
    public boolean permitsFlight(int x, int y, int z) {
        return RtsConfig.movementStrategy.canTakeOff()
                && !FlightZone.contains(StorageAccessConfig.get().flightZones(),x,y,z)
                && (walkArea == null || !walkArea.contains(x,y,z));
    }

    private static boolean flightEquipment(EntityPlayerSP player) {
        return player.capabilities.allowFlying || GtnhMobilityInspector.inspect(player).canJetpackFly;
    }

    /** 飞行中途一度看得到目标，不代表停稳后仍够得到。 */
    public boolean settlingFlight(Minecraft mc) {
        return isBusy() && (flightRoute || takeoffTicks > 0 || confirmingTicks > 0 || isActuallyFlying(mc));
    }

    private boolean canTakeOff(Minecraft mc) {
        EntityPlayerSP player = mc.thePlayer;
        if (input.walkOnly() || !RtsConfig.movementStrategy.canTakeOff() || !InputOverrideHandler.grounded(player)
                || player.ridingEntity != null || player.isOnLadder() || player.isInWater()
                || player.handleLavaMovement() || AutoInputGuard.manualProductionMovement(mc)) return false;
        if (lastLaunch != null) return false;
        var feet = InputOverrideHandler.getPlayerFeet(player);
        if (!flightEquipment(player) || !permitsFlight(feet.x,feet.y,feet.z)
                || !permitsFlight(feet.x,feet.y+1,feet.z)) return false;
        return mc.theWorld.getCollidingBoundingBoxes(player, player.boundingBox.addCoord(0, TAKEOFF_HEIGHT, 0)).isEmpty();
    }

    private boolean beginTakeoff(Minecraft mc) {
        if (!allowTakeoffForGoal || takeoffFailed || flightRoute || !canTakeOff(mc)) return false;
        EntityPlayerSP player = mc.thePlayer;
        if (inProgress != null) inProgress.cancel();
        inProgress = null;
        input.clearAllKeys();
        input.clearLookTarget();
        input.tick(mc, true);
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
        discardContinuation();
        lastEndpoint = null;
        noPath = false;
        takeoffTicks = 0;
        takeoffFailed = mustLand = walkFallback = false;
        triedAnotherLaunchSite = false;
        confirmingTicks = settleTicks = 0;
        manualOverride = false;
        flightRoute = false;
        requestLanding = false;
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
            inFlightJump = new TakeoffInput.InFlightJump();
        }
        boolean hovering = flightRoute && !mustLand && !requestLanding && activeGoal != null
                && !activeGoal.requiresGround() && !player.onGround && Math.abs(player.motionY) <= .10
                && GtnhMobilityInspector.inspect(player).isHoverMode;
        boolean grounded = (!hovering && InputOverrideHandler.grounded(player)) || player.isInWater() || player.handleLavaMovement()
                || player.isOnLadder() || player.ridingEntity != null;
        GtnhMobilityInspector.MobilityProfile mobility = grounded ? null : GtnhMobilityInspector.inspect(player);
        boolean manualJump = !grounded && mc.inGameHasFocus && mc.currentScreen == null && mc.gameSettings != null
                && AutoInputGuard.physicalBindingDown(mc.gameSettings.keyBindJump);
        return flightTracker.sample(player.ticksExisted, grounded, player.capabilities.isFlying,
                mobility != null && mobility.canJetpackFly, mobility != null && mobility.isHoverMode,
                manualJump || (RtsConfig.movementStrategy.canTakeOff() && takeoffTicks > 0 && input.isForced(InputOverrideHandler.Input.JUMP)),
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
        if (!RtsConfig.movementStrategy.canTakeOff() || mc.thePlayer.ticksExisted - takeoffStartTick >= 40
                || !FlightPlan.nearLaunch(lastLaunch, mc.thePlayer.posX, mc.thePlayer.posZ)) {
            lastLaunch = null;
        }
        if (AutoInputGuard.manualProductionMovement(mc)) {
            if (activeGoal != null) {
                discardContinuation();
                manualOverride = true;
                confirmingTicks = settleTicks = takeoffTicks = 0;
                if (inProgress != null) inProgress.cancel();
                inProgress = null;
                currentExecutor = null;
            }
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
        if (manualOverride || confirmingTicks > 0) {
            if (confirmingTicks > 0 && !flying && flightTracker.pending() && --confirmingTicks > 0) return;
            confirmingTicks = 0;
            manualOverride = false;
            flightRoute = flying;
            recovery.clear();
            input.stopAll(mc);
            startPathCalculation(mc, feet, activeGoal, "接回控制或确认飞行");
            return;
        }
        PathExecutor exec = currentExecutor;
        boolean safetyChanged = routeSafety != RtsConfig.flightSafety
                && !(flying && exec != null && exec.crossingPassage(mc.thePlayer));
        if (safetyChanged || routeStrategy != RtsConfig.movementStrategy || routeZones != StorageAccessConfig.get().flightZones()
                || flying && !mustLand && !permitsFlight(feet.x,feet.y,feet.z)) {
            takeoffTicks = settleTicks = 0;
            takeoffFailed = false;
            flightRoute = flying;
            currentExecutor = null;
            input.stopAll(mc);
            recovery.clear();
            startPathCalculation(mc, feet, activeGoal, "移动设置或禁飞区变化");
            return;
        }
        if (takeoffTicks > 0) {
            EntityPlayerSP player = mc.thePlayer;
            boolean clearOfGround = flying && player.boundingBox.minY >= launchY + TAKEOFF_HEIGHT;
            if (!clearOfGround && RtsConfig.movementStrategy.canTakeOff() && !input.walkOnly() && --takeoffTicks > 0
                    && player.ridingEntity == null && !player.isInWater() && !player.handleLavaMovement()
                    && !player.isOnLadder() && (player.capabilities.allowFlying || GtnhMobilityInspector.inspect(player).canJetpackFly)) {
                int elapsed = player.ticksExisted - takeoffStartTick;
                var aim = exec == null ? null : exec.launchAim();
                // 开阔处起跳就带上水平方向。有墙或台阶时先爬高，不能用斜飞切过障碍。
                if (aim != null && !player.isCollidedHorizontally && player.boundingBox != null
                        && mc.theWorld.getCollidingBoundingBoxes(player, player.boundingBox.addCoord(
                                aim.x + .5 - player.posX, Math.max(0, aim.y - player.boundingBox.minY),
                                aim.z + .5 - player.posZ)).isEmpty())
                    PathExecutor.steerHorizontal(player, input, aim.x + .5 - player.posX, aim.z + .5 - player.posZ, false);
                else input.clearAllKeys();
                input.setInput(InputOverrideHandler.Input.JUMP,
                        inFlightJump.launch(player.ticksExisted, elapsed, player.capabilities.isFlying));
                input.tick(mc, true);
                return;
            }
            GtnhRtsMod.LOG.debug("[Takeoff] Finished @{} airRoute={} nativeFlight={} heightGain={}",
                    feet, flying, player.capabilities.isFlying, player.boundingBox.minY - launchY);
            takeoffTicks = 0;
            takeoffFailed = !flying;
            flightRoute = flying;
            // 原地起飞已包含在这次搜索中。正常抵达就接着飞，不松键等第二次异步寻路。
            exec = flying && exec != null ? exec.afterTakeoff(feet) : null;
            currentExecutor = exec;
            if (exec == null) {
                input.stopAll(mc);
                startPathCalculation(mc, feet, activeGoal, flying ? "起飞偏离预定航线" : "未能起飞");
                return;
            }
            state = State.PATHING;
            input.clearAllKeys();
        }
        Goal.StopView stops = MinecraftWorldView.liveStops(mc.theWorld);
        if (flightRoute != flying) {
            if (!flying && lastLaunch != null && !requestLanding && !mustLand
                    && activeGoal instanceof Goals.VisibleStand stand && !stand.sharedStands().isEmpty()) {
                // 换过起飞点仍落回原处，沿已有地面候选去梯口，避免两处反复起跳。
                if (triedAnotherLaunchSite) takeoffFailed = true;
                triedAnotherLaunchSite = true;
                FailureLog.event("起飞后切回地面寻路 feet=" + feet + " ticks=" + (mc.thePlayer.ticksExisted - takeoffStartTick)
                        + " onGround=" + mc.thePlayer.onGround + " flying=" + mc.thePlayer.capabilities.isFlying
                        + " motionY=" + mc.thePlayer.motionY + " next=" + getNextWaypoint());
            }
            takeoffTicks = 0;
            flightRoute = flying;
            settleTicks = 0;
            if (InputOverrideHandler.grounded(mc.thePlayer) && (exec == null ? activeGoal.canStopAt(stops, feet) : exec.hasReachedGoal(stops, feet))) {
                finishAtGoal(mc, feet);
                return;
            }
            currentExecutor = null;
            input.stopAll(mc);
            startPathCalculation(mc, feet, activeGoal, flying ? "进入飞行" : "退出飞行");
            return;
        }
        boolean stableHeight = flightRoute || InputOverrideHandler.grounded(mc.thePlayer)
                || !activeGoal.requiresGround() && (mc.thePlayer.isInWater() || mc.thePlayer.isOnLadder());
        if (stableHeight && exec != null && continuation != null && exec.atJoin(feet)) {
            currentExecutor = exec = continuation;
            continuation = null;
            state = State.PATHING;
            continuedSegments++;
            recovery.reachedWaypoint(feet);
            searchStart = exec.getPath().start();
        }
        boolean transition = exec != null && exec.getPath().transition != PathResult.Transition.NONE;
        if (flightRoute && (requestLanding || transition) && settleTicks > 0) {
            int x = feet.x, z = feet.z;
            int layer = FlightMotion.landingLayer(mc.thePlayer.boundingBox.minY,
                    y -> InputOverrideHandler.isStandableTile(mc.theWorld, x, y, z)
                            ? InputOverrideHandler.resolveStandSurfaceY(mc.theWorld, x, y, z) : Double.NaN);
            if (layer != feet.y) feet = new BlockPos3(x, layer, z);
        }
        if (stableHeight && transition && exec.getPath().dest().equals(feet)) {
            changeTravelMode(mc, feet, exec.getPath().transition);
            return;
        }
        if (stableHeight && !mustLand && (exec == null || !exec.isOnStairStep())
                && (exec == null ? activeGoal.canStopAt(stops, feet) : exec.hasReachedGoal(stops, feet))) {
            finishAtGoal(mc, feet);
            return;
        }

        if (exec == null && inProgress == null) {
            // 减速或落地期间被惯性带离停靠格，必须从实时位置重算，不能空等已经取消的搜索。
            input.stopAll(mc);
            startPathCalculation(mc, feet, activeGoal, "减速时离开停靠位置");
            return;
        }

        if (exec != null) {
            if (!exec.isFinished() && continuation == null && lookAhead == null && !mustLand && clientTick >= nextLookAheadTick
                    && exec.getPath().needsContinuation(exec.getIndex(), Math.hypot(mc.thePlayer.motionX,mc.thePlayer.motionZ))) {
                calculateSegment(mc, exec.getPath().dest(), activeGoal, exec);
            }
            int previousIndex = exec.getIndex();
            exec.tick(mc, input, walkArea);
            if (exec.getIndex() > previousIndex) recovery.reachedWaypoint(feet);
            if (exec.isFinished() && lookAhead != null && exec.getPath().dest().equals(feet)) {
                // 慢区块或复杂绕路可能仍在计算同一个起点，保留已做的工作。
                input.clearAllKeys();
                state = State.CALCULATING;
            } else if (exec.isFinished()) {
                // 下台阶或跳下后，路径末端可能比落地早几刻。等落稳再判断，避免空中逐刻重算同一段。
                if (!stableHeight && !flightRoute && feet.x == exec.getPath().dest().x
                        && feet.z == exec.getPath().dest().z && mc.thePlayer.motionY < 0
                        && feet.y >= exec.getPath().dest().y && ++settleTicks <= 10) {
                    input.clearAllKeys();
                    applyMotion(mc);
                    return;
                }
                currentExecutor = null;
                if (activeGoal != null && (transition || !stableHeight || !exec.hasReachedGoal(stops, feet))) {
                    // 到达路径段末尾仍要核对真实脚下位置，避免在楼板另一边或门洞内宣告到达。
                    startPathCalculation(mc, feet, activeGoal, transition ? "起降点偏移"
                            : !stableHeight ? "落地位置变化" : "本段结束，目标未到");
                } else {
                    finishAtGoal(mc, feet);
                    return;
                }
            } else if (exec.isFailed()) {
                FailureLog.event("路径执行受阻 feet=" + feet + " waypoint=" + exec.getIndex()
                        + "/" + exec.getPath().length() + " next=" + getNextWaypoint()
                        + " from=" + exec.getPath().positions.get(exec.getIndex())
                        + " grounded=" + InputOverrideHandler.grounded(mc.thePlayer)
                        + " flight=" + flightRoute + " blocked=" + exec.hasBlockedWalkingStep());
                currentExecutor = null;
                input.stopAll(mc);
                if (exec.hasBlockedWalkingStep() && exec.getIndex() < exec.getPath().moves.size()) {
                    int index = exec.getIndex();
                    BlockPos3 from = exec.getPath().positions.get(index);
                    BlockPos3 to = exec.getPath().positions.get(index + 1);
                    if (flightRoute && from.y == to.y) recovery.rememberBlockedAirspace(to, clientTick);
                    else if (flightRoute) recovery.rememberBlockedStep(from, to, clientTick);
                    else recovery.rememberFailedWalk(feet, from, to, clientTick);
                }
                if (recovery.exhaustedRetries(feet)) {
                    if (exec.getPath().reachedGoal) lastEndpoint = exec.getPath().dest();
                    failSearch("Path execution stalled or deviated 3 times near " + feet);
                    return;
                }
                startPathCalculation(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer), activeGoal, "路线受阻或偏离");
            }
        }

        if (state == State.CALCULATING && !input.walkOnly()) {
            if (flightRoute) {
                // 推力式背包在等待空中路线时只在掉高度时补推力。
                input.setInput(InputOverrideHandler.Input.JUMP, !mc.thePlayer.capabilities.isFlying && mc.thePlayer.motionY < 0);
            } else {
                input.setSwimming(InputOverrideHandler.swimming(mc.thePlayer, feet));
            }
        }
        applyMotion(mc);
    }

    private void changeTravelMode(Minecraft mc, BlockPos3 feet, PathResult.Transition change) {
        if (change == PathResult.Transition.TAKE_OFF) {
            if (beginTakeoff(mc)) return;
            // 装备状态在规划后变化、顶上出现障碍等情况直接接续地面路线。
            takeoffFailed = true;
            currentExecutor = null;
            input.stopAll(mc);
            startPathCalculation(mc, feet, activeGoal, "起飞条件变化");
            return;
        }
        EntityPlayerSP player = mc.thePlayer;
        if (!InputOverrideHandler.isStandableTile(mc.theWorld,feet.x,feet.y,feet.z) || ++settleTicks > 75) {
            if (walkFallback) {
                failSearch("Could not land safely before walking at " + feet);
                return;
            }
            currentExecutor = null;
            input.stopAll(mc);
            startPathCalculation(mc, feet, activeGoal, "着陆点不再可用");
            return;
        }
        double dx = feet.x + .5 - player.posX, dz = feet.z + .5 - player.posZ;
        input.clearAllKeys();
        PathExecutor.steerHorizontal(player,input,dx,dz,false);
        boolean centered = FlightMotion.centered(dx,dz,player.motionX,player.motionZ);
        PathExecutor.applyLift(player,input,GtnhMobilityInspector.inspect(player),0,centered);
        applyMotion(mc);
    }

    private void applyMotion(Minecraft mc) {
        if (flightRoute && mc.thePlayer.capabilities.isFlying) {
            var jump = InputOverrideHandler.Input.JUMP;
            input.setInput(jump, inFlightJump.apply(mc.thePlayer.ticksExisted, input.isForced(jump)));
        }
        input.tick(mc, isBusy());
    }

    private void finishAtGoal(Minecraft mc, BlockPos3 feet) {
        discardContinuation();
        EntityPlayerSP player = mc.thePlayer;
        if (inProgress != null) inProgress.cancel();
        inProgress = null;
        boolean hoverHere = approach && activeGoal instanceof Goals.VisibleStand && !requestLanding
                && !activeGoal.requiresGround() && !mustLand && flightRoute;
        boolean inReach = hoverHere && FlightMotion.settled(Math.hypot(player.motionX, player.motionZ), player.motionY);
        if (!inReach && !activeGoal.requiresGround() && !player.onGround && InputOverrideHandler.grounded(player)) {
            // 贴地悬停没有地面摩擦。先收掉横向惯性，不再发潜行或重复降落指令。
            double dx = feet.x + .5 - player.posX, dz = feet.z + .5 - player.posZ;
            if (!FlightMotion.centered(dx,dz,player.motionX,player.motionZ) && ++settleTicks <= 30) {
                input.clearAllKeys();
                PathExecutor.steerHorizontal(player, input, dx, dz, false);
                applyMotion(mc);
                return;
            }
        } else if (!inReach && !player.onGround && (activeGoal.requiresGround() || flightRoute && !input.walkOnly())) {
            double speed = Math.hypot(player.motionX, player.motionZ);
            double dx = feet.x + 0.5 - player.posX, dz = feet.z + 0.5 - player.posZ;
            double dy = feet.y + FlightMotion.HEIGHT_OFFSET - player.boundingBox.minY;
            boolean centered = FlightMotion.centered(dx, dz, player.motionX, player.motionZ);
            boolean landing = activeGoal.requiresGround() || requestLanding && canLandAtGoal(mc, feet);
            boolean correctingHeight = player.capabilities.isFlying
                    && FlightMotion.nativeLift(dy, player.motionY, false) != FlightMotion.Lift.COAST;
            if (landing || !centered || correctingHeight || !FlightMotion.settled(speed, player.motionY)) {
                // 慢速悬停背包下降四格就可能用去 40 刻，另留对中与半砖着陆时间。
                if (++settleTicks > (landing ? 75 : 45)) {
                    failSearch("Flight could not settle at " + feet);
                    return;
                }
                input.clearAllKeys();
                PathExecutor.steerHorizontal(player, input, hoverHere ? 0 : dx, hoverHere ? 0 : dz, false);
                PathExecutor.applyLift(player, input, GtnhMobilityInspector.inspect(player),
                        hoverHere || landing && !centered ? 0 : dy, landing && centered);
                applyMotion(mc);
                return;
            }
        }
        // 限行区或切换移动模式时，不能跳过着陆就宣告完成。
        if (activeGoal.requiresGround()
                && !activeGoal.canFinishAt(MinecraftWorldView.liveStops(mc.theWorld), feet, player.onGround)) {
            currentExecutor = null;
            input.stopAll(mc);
            startPathCalculation(mc, feet, activeGoal, "尚未到达可落脚位置");
            return;
        }
        currentExecutor = null;
        activeGoal = null;
        lastEndpoint = feet;
        state = State.ARRIVED;
        FailureLog.event("抵达 " + feet + (continuedSegments > 0 ? " 途中续接=" + continuedSegments : "")
                + (blockedAttempts > 0 && clientTick - blockedAt <= 200 ? " 更换路线成功，受阻次数=" + blockedAttempts : ""));
        blockedAttempts = 0;
        settleTicks = takeoffTicks = 0;
        input.finishPath(mc);
    }

    /** 高空精确目标保持悬停。范围目标只在同一列、同一目标内且有安全支撑的位置落地。 */
    private boolean canLandAtGoal(Minecraft mc, BlockPos3 feet) {
        Goal.StopView stops = MinecraftWorldView.liveStops(mc.theWorld);
        return FlightMotion.canLand(feet.y, y -> activeGoal.canStopAt(stops, feet.x, y, feet.z),
                y -> InputOverrideHandler.isStandableTile(mc.theWorld, feet.x, y, feet.z),
                y -> InputOverrideHandler.isFlightVantage(mc.theWorld, feet.x, y, feet.z));
    }

    private void discardContinuation() {
        if (lookAhead != null) lookAhead.cancel();
        if (currentExecutor != null && continuation != null) currentExecutor.prepareContinuation(null);
        lookAhead = null;
        continuation = null;
        nextLookAheadTick = 0;
    }

    private void startPathCalculation(Minecraft mc, BlockPos3 start, Goal goal, String reason) {
        discardContinuation();
        if (recovery.repeatedSearch(start)) {
            failSearch("Path search repeated without moving near " + start);
            return;
        }
        searchStart = start;
        routeStrategy = RtsConfig.movementStrategy;
        routeSafety = RtsConfig.flightSafety;
        routeZones = StorageAccessConfig.get().flightZones();
        settleTicks = 0;
        if (++searches > 1) FailureLog.event("重算路径 #" + searches + " " + reason + " from=" + start + " to=" + goal
                + " 飞行路线=" + flightRoute + " 原版飞行=" + mc.thePlayer.capabilities.isFlying
                + " 落地=" + mc.thePlayer.onGround + " 纵向速度=" + mc.thePlayer.motionY);
        AStarPathFinder prev = inProgress;
        if (prev != null) {
            prev.cancel();
        }
        mustLand = flightRoute && (walkFallback || !permitsFlight(start.x,start.y,start.z));
        calculateSegment(mc, start, goal, null);
    }

    private void calculateSegment(Minecraft mc, BlockPos3 start, Goal goal, PathExecutor owner) {
        var planningWorld = mc.theWorld;
        boolean flying = flightRoute;
        int chunkRadius = Math.max(8, (RtsConfig.stationScanRadius >> 4) + 2);
        boolean requireComplete = MiningManager.get().getMiner().isActive() && !(goal instanceof Goals.GroundNear);
        BlockPos3 destination = Goals.approach(goal, start);
        if (destination != null && destination.distSq(start) >= 96 * 96)
            chunkRadius = Math.max(chunkRadius, mc.gameSettings.renderDistanceChunks + 1);
        if (requireComplete) chunkRadius = Math.max(chunkRadius, mc.gameSettings.renderDistanceChunks + 1);
        if (goal instanceof Goals.VisibleStand stand) {
            // 盘点要求一次找到完整路线。远处已加载的领地也要纳入寻路快照，仍只读客户端区块。
            int targetDistance = Math.max(Math.abs((stand.target().x >> 4) - (start.x >> 4)),
                    Math.abs((stand.target().z >> 4) - (start.z >> 4)));
            chunkRadius = Math.max(chunkRadius, Math.min(targetDistance + 2, mc.gameSettings.renderDistanceChunks + 2));
        }
        MinecraftWorldView worldView = MinecraftWorldView.capture(
                mc.theWorld, mc.thePlayer, chunkRadius, allowBreakForGoal, allowPlaceForGoal, false);
        worldView.setMiningBounds(MiningManager.get().getMiner().pathBreakBounds(start));
        boolean mayLaunch = !walkFallback && allowTakeoffForGoal && routeStrategy.canTakeOff() && !takeoffFailed
                && goal.allowsStep(start.y, start.y + 1) && flightEquipment(mc.thePlayer)
                && mc.thePlayer.ridingEntity == null;
        // 刚起飞又回到原处时，原地再飞会被按键控制拒绝。让高炉路线直接比较楼梯和别处起飞。
        BlockPos3 recent = goal instanceof Goals.VisibleStand stand && !stand.sharedStands().isEmpty()
                ? lastLaunch : null;
        FlightPlan flight = flightRoute || mayLaunch ? new FlightPlan(worldView, start,
                walkFallback ? MovementStrategy.WALK : routeStrategy, routeSafety,
                flightRoute, mayLaunch, routeZones, walkArea, recent) : null;
        AStarPathFinder finder = new AStarPathFinder(start, goal, worldView, walkArea, flight);
        if (owner == null) {
            inProgress = finder;
            state = State.CALCULATING;
        } else {
            lookAhead = finder;
        }

        long primaryMs = RtsConfig.pathPrimaryTimeoutMs;
        // 盘点的候选已经全部加载。首轮搜索没有完整的开箱路线就继续检查下一个容器。
        long failMs = goal.requiresCompletePath() ? Math.min(500, RtsConfig.pathFailureTimeoutMs) : RtsConfig.pathFailureTimeoutMs;

        Map<Long, Map<Long, Double>> blockedStepCosts = recovery.snapshot(clientTick);
        executor.execute(() -> {
            Optional<PathResult> result;
            try {
                result = finder.calculate(primaryMs, failMs, blockedStepCosts, requireComplete);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.error("automatic pathfinding threw exception", t);
                mc.func_152344_a(() -> {
                    if (lookAhead == finder) {
                        lookAhead = null;
                        nextLookAheadTick = clientTick + 20;
                    }
                    if (inProgress == finder && activeGoal == goal) failSearch("Pathfinder error: " + t.getMessage(), t);
                });
                return;
            }
            mc.func_152344_a(() -> {
                // 与取消、换目标和逐 tick 执行在同一线程交接，迟到的结果不能重启旧路线。
                if (owner != null) {
                    if (lookAhead != finder) return;
                    lookAhead = null;
                    if (currentExecutor != owner || activeGoal != goal || flightRoute != flying
                            || mc.theWorld != planningWorld) return;
                    if (result.isEmpty() || result.get().moves.isEmpty() && result.get().transition == PathResult.Transition.NONE) {
                        // 新区块还未同步，继续走当前路线，稍后从更新的视图再试。
                        nextLookAheadTick = clientTick + 10;
                        return;
                    }
                    continuation = new PathExecutor(result.get(), allowBreakForGoal, allowPlaceForGoal,
                            flying, worldView, requireComplete);
                    owner.prepareContinuation(result.get());
                    return;
                }
                if (inProgress != finder || activeGoal != goal) return;
                if (result.isEmpty()) {
                    if (retryOnFoot(flying, mustLand, walkFallback) && mc.theWorld == planningWorld && mc.thePlayer != null) {
                        // Reuse the normal landing search. Only switch to ground movement after observing touchdown.
                        walkFallback = true;
                        flightRoute = isActuallyFlying(mc);
                        input.stopAll(mc);
                        startPathCalculation(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer), goal, "空中不可达，改走地面");
                        return;
                    }
                    noPath = true;
                    failSearch("No valid path found to " + goal);
                    return;
                }
                inProgress = null;
                currentExecutor = new PathExecutor(result.get(), allowBreakForGoal, allowPlaceForGoal,
                        flightRoute, worldView, requireComplete);
                if (goal instanceof Goals.VisibleStand stand && !stand.sharedStands().isEmpty()) {
                    FailureLog.event("高炉寻路 首选=" + stand.sharedStands().get(0) + " 本段终点=" + result.get().dest()
                            + " 移动=" + (flightRoute ? "飞行" : "步行") + " 切换=" + result.get().transition);
                }
                state = State.PATHING;
            });
        });
    }

    private void failSearch(String reason) {
        failSearch(reason, null);
    }

    private void failSearch(String reason, Throwable cause) {
        discardContinuation();
        if (approach && cause == null) {
            if (clientTick - blockedAt > 200 || !java.util.Objects.equals(blockedStart, routeStart)
                    || !java.util.Objects.equals(blockedGoal, routeDestination)) blockedAttempts = 0;
            blockedStart = routeStart;
            blockedAt = clientTick;
            blockedGoal = routeDestination;
            FailureLog.event("寻路受阻 #" + (++blockedAttempts) + " " + routeStart + " → " + routeDestination
                    + " 重算=" + searches + " 飞行=" + flightRoute + " " + reason);
        } else FailureLog.record(Minecraft.getMinecraft(), "寻路", "from=" + routeStart + " to=" + activeGoal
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
