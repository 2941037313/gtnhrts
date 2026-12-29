package com.rtsforeman.legacy.features.mining.automation;

import com.rtsforeman.legacy.navigation.api.Rotation;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler.Input;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.world.BlockPos3;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.world.World;

final class SwimToShore {
    enum Result { SWIMMING, LANDED, BLOCKED }

    private ArrayDeque<BlockPos3> route = new ArrayDeque<>();
    private final Set<BlockPos3> blocked = new HashSet<>();
    private int stalls, idleTicks;
    private int openWaterDx, openWaterDz;
    private double bestDistance = Double.POSITIVE_INFINITY;

    BlockPos3 destination() { return route.peekLast(); }

    Result tick(Minecraft mc, InputOverrideHandler input, int goalX, int goalZ) {
        EntityPlayerSP p = mc.thePlayer;
        World world = mc.theWorld;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(p);
        if (p.onGround && !p.isInWater() && dryStand(world, feet.x, feet.y, feet.z)) return Result.LANDED;
        input.clearAllKeys();
        input.setInput(Input.JUMP, true);
        if (route.isEmpty()) {
            int y = feet.y;
            if (!water(world, feet.x, y, feet.z) && water(world, feet.x, y - 1, feet.z)) y--;
            while (y < 254 && water(world, feet.x, y + 1, feet.z)) y++;
            BlockPos3 start = new BlockPos3(feet.x, y, feet.z);
            int aimX = openWaterDx == 0 && openWaterDz == 0 ? goalX : start.x + 2 * openWaterDx;
            int aimZ = openWaterDx == 0 && openWaterDz == 0 ? goalZ : start.z + 2 * openWaterDz;
            boolean distantGoal = Math.max(Math.abs(goalX - start.x), Math.abs(goalZ - start.z)) > ShorePath.RADIUS;
            boolean headingTowardGoal = (openWaterDx == 0 && openWaterDz == 0)
                    || openWaterDx * (goalX - start.x) + openWaterDz * (goalZ - start.z) > 0;
            route = ShorePath.find(start, aimX, aimZ, distantGoal && headingTowardGoal, pos -> cell(world, pos), blocked);
            if (!route.isEmpty()) {
                BlockPos3 end = route.getLast();
                if (cell(world, end) == ShorePath.Cell.WATER) {
                    openWaterDx = end.x - start.x;
                    openWaterDz = end.z - start.z;
                } else {
                    openWaterDx = openWaterDz = 0;
                }
            }
            if (route.isEmpty()) return Result.BLOCKED;
        }
        BlockPos3 next = route.getFirst();
        ShorePath.Cell cell = cell(world, next);
        double dx = next.x + 0.5 - p.posX, dz = next.z + 0.5 - p.posZ;
        double horizontal = Math.hypot(dx, dz);
        double distance = horizontal + Math.max(0, next.y - p.boundingBox.minY);
        if (distance + 0.06 < bestDistance) {
            bestDistance = distance;
            idleTicks = 0;
        }
        if (cell == ShorePath.Cell.BLOCKED || ++idleTicks >= 45) {
            blocked.add(next);
            route.clear();
            resetWaypoint();
            if (++stalls >= 4) return Result.BLOCKED;
        } else {
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            Rotation dir = new Rotation(yaw, p.rotationPitch);
            input.setWalkLookTarget(dir, dir, true);
            input.setInput(Input.MOVE_FORWARD, horizontal > 0.12);
            if (cell == ShorePath.Cell.WATER && horizontal < 0.32 && p.boundingBox.minY >= next.y - 0.6) {
                route.removeFirst();
                resetWaypoint();
                stalls = 0;
            }
        }
        input.tick(mc, true);
        return Result.SWIMMING;
    }

    private void resetWaypoint() {
        idleTicks = 0;
        bestDistance = Double.POSITIVE_INFINITY;
    }

    private static ShorePath.Cell cell(World world, BlockPos3 pos) {
        if (!world.blockExists(pos.x, pos.y, pos.z)) return ShorePath.Cell.BLOCKED;
        // 对岸比水面高一格时，玩家要在水里持续向前并上浮，直到碰撞箱真正落在岸上。
        if (dryStand(world, pos.x, pos.y + 1, pos.z) || dryStand(world, pos.x, pos.y, pos.z)) return ShorePath.Cell.BANK;
        if (water(world, pos.x, pos.y, pos.z)
                && InputOverrideHandler.isPassableStandSpace(world, pos.x, pos.y + 1, pos.z)
                && InputOverrideHandler.isPassableStandSpace(world, pos.x, pos.y + 2, pos.z)) return ShorePath.Cell.WATER;
        return ShorePath.Cell.BLOCKED;
    }

    private static boolean dryStand(World world, int x, int y, int z) {
        return !water(world, x, y, z) && !water(world, x, y + 1, z)
                && InputOverrideHandler.isStandableTile(world, x, y, z);
    }

    private static boolean water(World world, int x, int y, int z) {
        return world.getBlock(x, y, z).getMaterial() == Material.water;
    }
}
