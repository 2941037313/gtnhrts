package com.rtsforeman.legacy.features.lootgames;

import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.api.Goal;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.HashSet;
import java.util.Set;

/** 棋盘交互只移动到能点到目标上表面的安全落脚点。仅在客户端选点，寻路线程拿到的是固定坐标。 */
final class PuzzleWalk {
    private Goal goal;
    private BlockPos3 target, stand;
    private final Set<BlockPos3> tried = new HashSet<>();

    void reset() {
        if (goal != null && NavigationEngine.get().ownsGoal(goal)) NavigationEngine.get().cancel();
        goal = null;
        target = stand = null;
        tried.clear();
    }

    boolean moving() { return goal != null; }

    boolean advance(Minecraft mc) {
        var nav = NavigationEngine.get();
        if (nav.ownsGoal(goal)) return true;
        if (nav.isBusy() || nav.getState() == NavigationEngine.State.IDLE) return false;
        goal = null;
        if (nav.getState() == NavigationEngine.State.ARRIVED) return true;
        return approach(mc, target, null);
    }

    boolean approach(Minecraft mc, BlockPos3 cell, PuzzleController.Hints grid) {
        var nav = NavigationEngine.get();
        if (nav.isBusy()) return false;
        if (!cell.equals(target)) {
            tried.clear();
            target = cell;
        }
        if (tried.size() >= 3) return false;
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        double reach = mc.playerController.getBlockReachDistance() - 0.4;
        double best = Double.NEGATIVE_INFINITY;
        stand = null;
        for (int dz = -3; dz <= 3; dz++) {
            for (int dx = -3; dx <= 3; dx++) {
                if (dx * dx + dz * dz > 9) continue;
                BlockPos3 pos = cell.offset(dx, 1, dz);
                if (pos.equals(feet) || tried.contains(pos)) continue;
                double score = score(pos, feet, cell, grid, reach);
                if (score <= best || !InputOverrideHandler.isStandableTile(mc.theWorld, pos.x, pos.y, pos.z)) continue;
                double floor = InputOverrideHandler.resolveStandSurfaceY(mc.theWorld, pos.x, pos.y, pos.z);
                var eye = Vec3.createVectorHelper(pos.x + 0.5, floor + 1.62, pos.z + 0.5);
                if (InputOverrideHandler.findReachableBlockSideHitFrom(mc.theWorld, eye, cell, reach,
                        ForgeDirection.UP, false) == null) continue;
                best = score;
                stand = pos;
            }
        }
        if (stand == null) return false;
        tried.add(stand);
        goal = Goals.block(stand);
        nav.setGoalAndPath(goal, false, false, false);
        return true;
    }

    // 兼顾走动距离和抵达后可以连续操作的格数。记忆灯优先站在正中，避免输入时来回走。
    static double score(BlockPos3 pos, BlockPos3 feet, BlockPos3 target, PuzzleController.Hints grid, double reach) {
        double travel = pos.dist(feet);
        if (grid == null) return -travel - 0.2 * pos.distSq(target.up());
        if (grid.size() == 3) return -travel - 2 * pos.distSq(grid.origin().offset(1, 1, 1));
        int covered = 0;
        for (int i = 0; i < grid.cells().length; i++) {
            int value = grid.cells()[i];
            if (value == 0 || value == PuzzleController.Hints.MINE) continue;
            int dx = grid.origin().x + i % grid.size() - pos.x;
            int dz = grid.origin().z + i / grid.size() - pos.z;
            if (dx * dx + dz * dz + 1.62 * 1.62 <= reach * reach) covered++;
        }
        return covered - travel - 0.15 * pos.distSq(target.up());
    }
}
