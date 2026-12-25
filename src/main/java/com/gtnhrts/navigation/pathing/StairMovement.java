// SPDX-License-Identifier: LGPL-3.0-or-later
// Adapted from Baritone v1.2.19, MovementAscend and MovementDescend (d9cb2d91).
package com.gtnhrts.navigation.pathing;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.api.Rotation;
import com.gtnhrts.navigation.control.InputOverrideHandler.Input;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.world.World;

import static com.gtnhrts.navigation.pathing.ActionCosts.*;

/** 1.7.10 的水平一步升降。长距离跌落共用入口代价，飞行和电梯使用各自的执行器。 */
final class StairMovement {
    static final int[][] ANCHORS = {{0,-1,0}, {1,0,0}, {-1,0,0}, {0,0,1}, {0,0,-1}};
    private static final double JUMP_TIME = ActionCosts.distanceToTicks(1.25) - ActionCosts.distanceToTicks(0.25);

    static boolean horizontalRiseOrDrop(MoveType move) {
        return move.dy != 0 && (move.dx != 0 || move.dz != 0);
    }

    static double mining(IWorldView w, int x, int y, int z, boolean fallingAbove) {
        if (w.isDangerous(x, y, z)) return COST_INF;
        if (w.canWalkThrough(x, y, z) || w.isDoorOrGate(x, y, z)) return 0;
        if (!w.allowBreak()) return COST_INF;
        double cost = w.getBreakCostTicks(x, y, z);
        while (fallingAbove && cost < COST_INF && y < 254 && w.isFallingBlock(x, y + 1, z)) {
            cost += w.getBreakCostTicks(x, ++y, z);
        }
        return cost;
    }

    /** 按进入方向评估从 {@code (fromX, fromY, fromZ)} 迈入目标格 {@code (x, y, z)} 的通行/挖掘耗时（支持单侧红石门禁方向性判定，FIX-066）。 */
    static double miningFrom(IWorldView w, int fromX, int fromY, int fromZ, int x, int y, int z, boolean fallingAbove) {
        if (w.isDangerous(x, y, z)) return COST_INF;
        if (w.canTraverseFrom(fromX, fromY, fromZ, x, y, z) || w.isDoorOrGateFrom(fromX, fromY, fromZ, x, y, z)) {
            return 0;
        }
        if (!w.allowBreak()) return COST_INF;
        double cost = w.getBreakCostTicks(x, y, z);
        while (fallingAbove && cost < COST_INF && y < 254 && w.isFallingBlock(x, y + 1, z)) {
            cost += w.getBreakCostTicks(x, ++y, z);
        }
        return cost;
    }

    static void ascendCost(IWorldView w, int x, int y, int z, int dx, int dz, MoveType.MoveResult out) {
        int nx = x + dx, nz = z + dz;
        if (y >= 253 || !w.isLoaded(nx, nz) || w.isClimbable(x, y - 1, z)
                || w.isDangerous(nx, y, nz) || (w.isFarmland(nx, y, nz) && !w.isWater(x, y, z))) return;
        if (!w.canWalkOn(x, y - 1, z) && !w.isWater(x, y, z) && !w.isClimbable(x, y, z)) return;
        if (w.isFallingBlock(x, y + 3, z) && (w.canWalkThrough(x, y + 1, z) || !w.isFallingBlock(x, y + 2, z))) return;

        boolean fromSlab = w.isBottomSlab(x, y - 1, z), toSlab = w.isBottomSlab(nx, y, nz);
        if (fromSlab && !toSlab) return;
        double walk = WALK_ONE_BLOCK_COST / Math.max(0.5, w.movementSpeedMultiplier());
        double cost = walk;
        if (!toSlab || fromSlab) {
            cost = w.isSoulSand(nx, y, nz) ? 2 * walk : Math.max(walk, JUMP_TIME);
            cost += 2; // 上游默认跳跃代价
        }
        if (!w.canWalkOn(nx, y, nz)) {
            if (!w.allowPlace() || !w.canPlaceAt(nx, y, nz)) return;
            boolean anchored = false;
            for (int[] d : ANCHORS) {
                int ax = nx + d[0], az = nz + d[2];
                if ((ax != x || az != z) && w.canPlaceAgainst(ax, y + d[1], az)) {
                    anchored = true;
                    break;
                }
            }
            if (!anchored) return;
            cost += w.placeBlockPenalty();
        }
        cost += mining(w, x, y + 2, z, false) + mining(w, nx, y + 1, nz, false) + mining(w, nx, y + 2, nz, true);
        if (cost < COST_INF) result(out, nx, y + 1, nz, cost);
    }

    static void descendCost(IWorldView w, int x, int y, int z, int dx, int dz, MoveType.MoveResult out) {
        int nx = x + dx, nz = z + dz;
        if (y <= 2 || !w.isLoaded(nx, nz) || w.isClimbable(x, y - 1, z)) return;
        double clear = mining(w, nx, y - 1, nz, false) + mining(w, nx, y, nz, false) + mining(w, nx, y + 1, nz, true);
        if (clear >= COST_INF) return;
        double edge = WALK_OFF_BLOCK_COST * (w.isSoulSand(x, y - 1, z) ? 2 : 1);
        // 从岸上只迈下一格进入静水表层。深水不需要实心河床，也不放宽高处跳水条件。
        if (clear == 0 && w.isStillWater(nx, y - 1, nz) && !w.isWater(nx, y, nz)
                && w.isWater(nx, y - 2, nz) && !w.isDangerous(nx, y - 2, nz)) {
            result(out, nx, y - 1, nz, edge + WALK_ONE_IN_WATER_COST);
            return;
        }
        if (w.canWalkOn(nx, y - 2, nz)) {
            if (w.isClimbable(nx, y - 1, nz) || w.isDangerous(nx, y - 2, nz) || w.isFarmland(nx, y - 2, nz)) return;
            result(out, nx, y - 1, nz, clear + edge + Math.max(FALL_N_BLOCKS_COST[1], CENTER_AFTER_FALL_COST));
            return;
        }
        if ((clear > 0 && w.isFallingBlock(nx, y + 2, nz)) || !w.canWalkThrough(nx, y - 2, nz)
                || w.isDangerous(nx, y - 2, nz)) return;
        int fallStart = y;
        double cost = clear + edge;
        for (int level = y - 3; level >= 1; level--) {
            int distance = fallStart - level;
            if (w.isDangerous(nx, level, nz)) return;
            if (w.isWater(nx, level, nz)) {
                if (w.isStillWater(nx, level, nz) && w.canWalkThrough(nx, level, nz)
                        && w.canWalkOn(nx, level - 1, nz) && !w.isDangerous(nx, level - 1, nz)) {
                    result(out, nx, level, nz, cost + FALL_N_BLOCKS_COST[distance]);
                }
                return;
            }
            if (distance <= 11 && w.isClimbable(nx, level, nz)) {
                cost += FALL_N_BLOCKS_COST[distance - 1] + LADDER_DOWN_ONE_COST;
                fallStart = level;
                continue;
            }
            if (w.canWalkThrough(nx, level, nz)) continue;
            if (w.canWalkOn(nx, level, nz) && !w.isBottomSlab(nx, level, nz) && !w.isFarmland(nx, level, nz)
                    && distance - 1 <= w.maxFallHeight()) {
                result(out, nx, level + 1, nz, cost + FALL_N_BLOCKS_COST[distance]);
            }
            return;
        }
    }

    private static void result(MoveType.MoveResult out, int x, int y, int z, double cost) {
        out.x = x;
        out.y = y;
        out.z = z;
        out.cost = cost;
    }

    static boolean atLanding(BlockPos3 feet, BlockPos3 dst, int dx, int dz) {
        return feet.y == dst.y && ((feet.x == dst.x && feet.z == dst.z)
                || (feet.x == dst.x + dx && feet.z == dst.z + dz));
    }

    static boolean canStartJump(double lateralSpeed, boolean headClear, double forwardDistance, double sideDistance) {
        return Math.abs(lateralSpeed) <= 0.1 && (headClear || (forwardDistance <= 1.2 && sideDistance <= 0.2));
    }

    private static void steer(EntityPlayerSP p, InputOverrideHandler input, double x, double z) {
        float yaw = (float) Math.toDegrees(Math.atan2(p.posX - x, z - p.posZ));
        Rotation target = new Rotation(yaw, p.rotationPitch);
        input.setWalkLookTarget(target, target, RtsConfig.freeLook);
        input.setInput(Input.MOVE_FORWARD, true);
    }

    static void ascend(World world, EntityPlayerSP p, InputOverrideHandler input, BlockPos3 src, BlockPos3 dst, BlockPos3 feet) {
        double x = dst.x + 0.5, z = dst.z + 0.5;
        steer(p, input, x, z);
        if (feet.y > src.y || (!p.onGround && !p.isInWater())) return;
        double rise = InputOverrideHandler.resolveStandSurfaceY(world, dst.x, dst.y, dst.z) - p.boundingBox.minY;
        if (rise <= p.stepHeight + 0.02) return;
        if (world.getBlock(dst.x, dst.y - 1, dst.z) instanceof net.minecraft.block.BlockStairs && !p.isCollidedHorizontally) return;
        boolean alongX = src.x != dst.x;
        double lateral = alongX ? p.motionZ : p.motionX;
        boolean open = true;
        for (int i = 1; i < ANCHORS.length; i++) {
            int[] d = ANCHORS[i];
            if (!InputOverrideHandler.isPassableStandSpace(world, src.x + d[0], src.y + 2, src.z + d[2])) {
                open = false;
                break;
            }
        }
        double forward = Math.abs(alongX ? x - p.posX : z - p.posZ);
        double side = Math.abs(alongX ? z - p.posZ : x - p.posX);
        if (canStartJump(lateral, open, forward, side)) input.setInput(Input.JUMP, true);
    }

    static void descend(World world, EntityPlayerSP p, InputOverrideHandler input, BlockPos3 src, BlockPos3 dst,
                        BlockPos3 next, int runningTicks) {
        int dx = dst.x - src.x, dz = dst.z - src.z;
        int beyondX = dst.x + dx, beyondZ = dst.z + dz;
        boolean safe = next == null || next.x - dst.x != dx || next.z - dst.z != dz || next.y > dst.y;
        if (!safe && !InputOverrideHandler.isPassableStandSpace(world, beyondX, dst.y, beyondZ)
                && InputOverrideHandler.isPassableStandSpace(world, beyondX, dst.y + 1, beyondZ)
                && InputOverrideHandler.isPassableStandSpace(world, beyondX, dst.y + 2, beyondZ)) safe = true;
        for (int dy = 0; dy <= 2 && !safe; dy++) {
            safe = InputOverrideHandler.isDangerousStandBlock(world.getBlock(beyondX, dst.y + dy, beyondZ));
        }
        if (!safe && dst.equals(InputOverrideHandler.getPlayerFeet(p))
                && Math.hypot(p.posX - dst.x - 0.5, p.posZ - dst.z - 0.5) <= 0.25) return;
        double offset = 0;
        if (safe) offset = -0.17;
        else if (runningTicks < 20 && Math.hypot(p.posX - src.x - 0.5, p.posZ - src.z - 0.5) < 1.25) offset = 1;
        steer(p, input, dst.x + 0.5 + dx * offset, dst.z + 0.5 + dz * offset);
    }
}
