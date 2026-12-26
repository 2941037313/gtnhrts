package com.gtnhrts.features.botania;

import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.api.Rotation;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.control.InputOverrideHandler.AimHit;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Bounded, non-destructive paths. Keep the player out of the plate's pickup radius until the craft ends. */
final class BotaniaMovement {
    enum Approach { THROW, CLICK, PLATE, PLACE }
    private BlockPos3 goal;
    private int ticks;
    private boolean walking;
    private String failure = "";

    String failure() { return failure; }

    void cancel() {
        if (walking) NavigationEngine.get().cancel();
        goal = null;
        ticks = 0;
        walking = false;
        failure = "";
    }

    static boolean suitable(Approach approach, double dx, double dy, double dz) {
        double d = dx * dx + dz * dz;
        return switch (approach) {
            case THROW -> d <= 2.65 && dy >= -0.1 && dy <= 1.6;
            // Pickup checks a box, not spherical distance. A diagonal stand can still vacuum the inputs.
            case PLATE -> Math.max(Math.abs(dx), Math.abs(dz)) >= 1.6 && d <= 15.5;
            case CLICK -> true;
            case PLACE -> (Math.abs(dx) > 0.82 || Math.abs(dz) > 0.82) && dy >= 0.0;
        };
    }

    AimHit reach(Minecraft mc, BlockPos3 target, Approach approach) {
        var nav = NavigationEngine.get();
        var player = mc.thePlayer;
        var feet = InputOverrideHandler.getPlayerFeet(player);
        AimHit hit = approach == Approach.PLACE
                ? InputOverrideHandler.findReachableBlockSideHit(mc, target, ForgeDirection.UP, false)
                : InputOverrideHandler.findReachableBlockHit(mc, target);
        double x = target.x + 0.5, z = target.z + 0.5;
        if (hit != null && suitable(approach, player.posX - x, feet.y - target.y, player.posZ - z)) {
            if (walking) {
                cancel();
                return null; // One settled tick before throwing, placing or clicking.
            }
            return hit;
        }
        if (!target.equals(goal)) {
            cancel();
            goal = target;
        }
        if (++ticks > 600) {
            failure = zhEn("无法到达可操作位置 ", "Cannot reach an interaction position at ") + target;
            return null;
        }
        if (!walking || !nav.isBusy() && ticks % 20 == 0) {
            var positions = new LinkedHashSet<BlockPos3>();
            for (BlockPos3 p : InputOverrideHandler.findLineOfSightStandCandidates(mc, target, true)) {
                if (!suitable(approach, p.x - target.x, p.y - target.y, p.z - target.z)) continue;
                if (approach == Approach.PLACE) {
                    Vec3 eye = Vec3.createVectorHelper(p.x + 0.5, p.y + 1.62, p.z + 0.5);
                    if (InputOverrideHandler.findReachableBlockSideHitFrom(mc.theWorld, eye, target,
                            mc.playerController.getBlockReachDistance(), ForgeDirection.UP, false) == null) continue;
                }
                positions.add(p);
            }
            if (positions.isEmpty() || walking && nav.failedToFindPath()) {
                failure = zhEn("没有可到达且无遮挡的站位 ", "No reachable clear line of sight to ") + target;
                return null;
            }
            nav.setGoalAndPath(new Goals.VisibleStand(target, positions), false, false);
            walking = true;
        }
        return null;
    }

    void collect(Minecraft mc, EntityItem drop) {
        if (drop == null) return;
        BlockPos3 pos = new BlockPos3((int) Math.floor(drop.posX), (int) Math.floor(drop.posY), (int) Math.floor(drop.posZ));
        if (!StorageAccessConfig.get().isMachinePartPermitted(pos)) {
            failure = zhEn("掉落物已离开允许的工作区 ", "Drop is outside the permitted work area ") + pos;
            return;
        }
        var nav = NavigationEngine.get();
        if (pos.equals(goal) && walking && (nav.isBusy() || ++ticks % 20 != 0)) return;
        if (!pos.equals(goal)) cancel();
        goal = pos;
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        // The vanilla pickup AABB is wider than the player. Try accessible adjacent tiles first.
        var stands = new LinkedHashSet<BlockPos3>();
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            for (int dy = -1; dy <= 0; dy++) {
                BlockPos3 spot = pos.offset(dx, dy, dz);
                if (!spot.equals(feet) && Math.abs(spot.x + 0.5 - drop.posX) < 1.32
                        && Math.abs(spot.z + 0.5 - drop.posZ) < 1.32
                        && InputOverrideHandler.isStandableTile(mc.theWorld, spot.x, spot.y, spot.z))
                    stands.add(spot);
            }
        }
        if (!stands.isEmpty()) {
            nav.setGoalAndPath(new Goals.VisibleStand(pos, stands), false, false);
            walking = true;
        }
    }

    static List<EntityItem> drops(Minecraft mc, BlockPos3 pos, double radius, double height) {
        var box = AxisAlignedBB.getBoundingBox(pos.x - radius, pos.y - 0.05, pos.z - radius,
                pos.x + 1 + radius, pos.y + height, pos.z + 1 + radius);
        var items = new ArrayList<EntityItem>();
        for (Object entity : mc.theWorld.getEntitiesWithinAABB(EntityItem.class, box)) {
            if (entity instanceof EntityItem drop && !drop.isDead && drop.getEntityItem() != null
                    && drop.getEntityItem().stackSize > 0) items.add(drop);
        }
        return items;
    }

    /** Vanilla Q release is 0.3 below the eye with a +0.1 Y boost. Aim for the lip, not the block centre. */
    static float pitch(double distance, double releaseAboveLip) {
        double bestError = Double.MAX_VALUE;
        int best = 90;
        for (int angle = -20; angle <= 90; angle++) {
            double radians = Math.toRadians(angle);
            double vx = 0.30 * Math.cos(radians), vy = 0.10 - 0.30 * Math.sin(radians);
            double x = 0, y = releaseAboveLip;
            for (int tick = 0; tick < 24; tick++) {
                double old = y;
                vy -= 0.04;
                y += vy;
                if (vy < 0 && y <= 0) {
                    double landing = x + vx * Math.min(1, Math.max(0, -old / vy));
                    double error = Math.abs(distance - landing);
                    if (error < bestError) {
                        bestError = error;
                        best = angle;
                    }
                    break;
                }
                x += vx;
                vx *= 0.98;
                vy *= 0.98;
            }
        }
        return best;
    }

    static void throwOne(Minecraft mc, BlockPos3 pos, boolean apothecary) {
        Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
        double dx = pos.x + 0.5 - eye.xCoord, dz = pos.z + 0.5 - eye.zCoord;
        double lip = pos.y + (apothecary ? 1.25 : 0.5);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        var look = new Rotation(yaw, pitch(Math.hypot(dx, dz), eye.yCoord - 0.3 - lip));
        InputOverrideHandler.syncPlayerPosAndLookPacket(mc, look);
        mc.thePlayer.dropOneItem(false);
    }
}
