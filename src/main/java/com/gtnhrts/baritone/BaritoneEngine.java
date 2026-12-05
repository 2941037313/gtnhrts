package com.gtnhrts.baritone;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goal;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.baritone.pathing.AStarPathFinder;
import com.gtnhrts.baritone.pathing.PathExecutor;
import com.gtnhrts.baritone.pathing.PathResult;
import com.gtnhrts.baritone.world.MinecraftWorldView;
import net.minecraft.client.Minecraft;

import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Client-side 1.7.10 Baritone pathing engine coordinating background A* search and tick-by-tick movement.
 */
public final class BaritoneEngine {
    public enum State {
        IDLE,
        CALCULATING,
        PATHING,
        ARRIVED,
        FAILED
    }

    private static final BaritoneEngine INSTANCE = new BaritoneEngine();

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gtnhrts-pathfinder");
        t.setDaemon(true);
        return t;
    });

    private final InputOverrideHandler input = new InputOverrideHandler();

    private volatile Goal activeGoal;
    private volatile AStarPathFinder inProgress;
    private volatile PathExecutor currentExecutor;
    private volatile State state = State.IDLE;
    private volatile String lastFailureReason = "";
    private int consecutiveFailures;
    private boolean allowBreakForGoal;
    private boolean allowPlaceForGoal;

    private BaritoneEngine() {}

    public static BaritoneEngine get() {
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

    public int getCurrentPathIndex() {
        PathExecutor exec = currentExecutor;
        return exec != null ? exec.getIndex() : 0;
    }

    public boolean isBusy() {
        return state == State.CALCULATING || state == State.PATHING;
    }

    public void setGoalAndPath(Goal goal) {
        setGoalAndPath(goal, RtsConfig.allowPathBreakBlocks, RtsConfig.allowPathPlaceBlocks);
    }

    public void setGoalAndPath(Goal goal, boolean allowBreak, boolean allowPlace) {
        if (goal == null) {
            cancel();
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            cancel();
            lastFailureReason = "Not in world";
            state = State.FAILED;
            return;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (goal.isInGoal(feet)) {
            cancel();
            state = State.ARRIVED;
            return;
        }
        if (com.gtnhrts.baritone.api.Goals.shouldKeepActiveSearch(
                this.activeGoal, this.allowBreakForGoal, this.allowPlaceForGoal,
                isBusy(), goal, allowBreak, allowPlace)) {
            return;
        }

        cancel();
        this.activeGoal = goal;
        this.allowBreakForGoal = allowBreak;
        this.allowPlaceForGoal = allowPlace;
        this.consecutiveFailures = 0;
        this.lastFailureReason = "";
        startPathCalculation(mc, feet, goal);
    }

    public void cancel() {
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

    public void onClientTick() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || mc.theWorld == null) {
            if (state != State.IDLE) {
                cancel();
            }
            return;
        }

        if (activeGoal == null) {
            if (!com.gtnhrts.oresim.OreSimManager.get().getMiner().isActivelyBreakingBlock()) {
                input.tick(mc, false);
            }
            return;
        }

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (activeGoal.isInGoal(feet)) {
            currentExecutor = null;
            AStarPathFinder pf = inProgress;
            if (pf != null) {
                pf.cancel();
                inProgress = null;
            }
            activeGoal = null;
            state = State.ARRIVED;
            input.stopAll(mc);
            return;
        }

        PathExecutor exec = currentExecutor;
        if (exec != null) {
            exec.tick(mc, input);
            if (exec.isFinished()) {
                currentExecutor = null;
                if (activeGoal != null && !activeGoal.isInGoal(InputOverrideHandler.getPlayerFeet(mc.thePlayer))) {
                    // Reached end of segment; calculate next segment
                    startPathCalculation(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer), activeGoal);
                } else {
                    activeGoal = null;
                    state = State.ARRIVED;
                    input.stopAll(mc);
                    return;
                }
            } else if (exec.isFailed()) {
                currentExecutor = null;
                consecutiveFailures++;
                if (consecutiveFailures >= 3) {
                    activeGoal = null;
                    lastFailureReason = "Path execution stalled or deviated 3 times";
                    state = State.FAILED;
                    input.stopAll(mc);
                    return;
                }
                startPathCalculation(mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer), activeGoal);
            }
        }

        input.tick(mc, state == State.PATHING || state == State.CALCULATING);
    }

    private void startPathCalculation(Minecraft mc, BlockPos3 start, Goal goal) {
        AStarPathFinder prev = inProgress;
        if (prev != null) {
            prev.cancel();
        }
        int chunkRadius = Math.max(8, (RtsConfig.stationScanRadius >> 4) + 2);
        MinecraftWorldView worldView = MinecraftWorldView.capture(
                mc.theWorld, mc.thePlayer, chunkRadius, allowBreakForGoal, allowPlaceForGoal);
        AStarPathFinder finder = new AStarPathFinder(start, goal, worldView);
        inProgress = finder;
        state = State.CALCULATING;

        long primaryMs = RtsConfig.pathPrimaryTimeoutMs;
        long failMs = RtsConfig.pathFailureTimeoutMs;

        executor.execute(() -> {
            try {
                Optional<PathResult> res = finder.calculate(primaryMs, failMs);
                if (inProgress != finder || activeGoal != goal) {
                    return; // superseded or canceled
                }
                inProgress = null;
                if (res.isPresent()) {
                    currentExecutor = new PathExecutor(res.get(), allowBreakForGoal, allowPlaceForGoal);
                    state = State.PATHING;
                } else {
                    activeGoal = null;
                    lastFailureReason = "No valid path found to " + goal;
                    state = State.FAILED;
                }
            } catch (Throwable t) {
                GtnhRtsMod.LOG.error("Baritone pathfinding threw exception", t);
                if (inProgress == finder) {
                    inProgress = null;
                    activeGoal = null;
                    lastFailureReason = "Pathfinder error: " + t.getMessage();
                    state = State.FAILED;
                }
            }
        });
    }
}
