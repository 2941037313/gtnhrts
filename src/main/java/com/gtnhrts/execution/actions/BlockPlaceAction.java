package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.api.Rotation;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.projection.GhostProjection;
import com.gtnhrts.projection.ProjectionManager;
import com.gtnhrts.projection.ProjectionMath;
import com.gtnhrts.recipe.ItemKeyAdapter;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C03PacketPlayer;
import net.minecraft.network.play.client.C0BPacketEntityAction;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.List;

/**
 * 100% legit Survival physical block/machine placement action driven by Baritone.
 *
 * <p>Never teleports or conjures blocks server-side. Walks the player within vanilla reach
 * (strictly outside the target block's bounding box), equips the item from inventory to hotbar
 * via standard {@code windowClick(MODE_HOTBAR_SWAP)}, orients the player yaw for the desired
 * machine facing, holds sneak when placing against interactive containers/machines, and executes
 * a genuine vanilla {@code playerController.onPlayerRightClick}.</p>
 */
public final class BlockPlaceAction implements IExecutionStep {
    private enum Phase {
        INIT,
        WALKING,
        PLACING,
        VERIFYING,
        ORIENTING
    }

    private static final int TARGET_HOTBAR_SLOT = 8; // last hotbar slot avoids clobbering player's pickaxe in slot 0
    private static final int MAX_PLACE_RETRIES = 4;

    private final GhostProjection projection;
    private Phase phase = Phase.INIT;
    private boolean triedRelaxedSide;
    private boolean triedTightVantage;
    private boolean triedScaffoldPath;
    private int placeRetries;
    private int swapRetries;
    private int verifyTicks;
    private int swapWaitTicks;
    private int orientAttempts;
    private int orientWaitTicks;
    private String failureReason = "";

    public BlockPlaceAction(GhostProjection projection) {
        this.projection = projection;
    }

    public GhostProjection getProjection() {
        return projection;
    }

    public BlockPos3 getTargetPos() {
        return projection.pos;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = RtsI18n.tr("gtnhrts.place.not_in_world", "Player not in world");
            return Status.FAILED;
        }

        BlockPos3 pos = projection.pos;
        // Already built? Done!
        if (projection.prototype != null && ProjectionManager.matchesWorldBlock(mc.theWorld, pos, projection.prototype)) {
            return Status.DONE;
        }

        // Obstructed by another non-replaceable block?
        Block existing = mc.theWorld.getBlock(pos.x, pos.y, pos.z);
        if (existing != null && !existing.isAir(mc.theWorld, pos.x, pos.y, pos.z)
                && !existing.isReplaceable(mc.theWorld, pos.x, pos.y, pos.z)) {
            failureReason = RtsI18n.trf("gtnhrts.place.obstructed",
                    "Target position @(%d,%d,%d) is occupied", pos.x, pos.y, pos.z);
            return Status.FAILED;
        }

        switch (phase) {
            case INIT: {
                com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                if (findItemSlotInInventory(mc.thePlayer) < 0) {
                    failureReason = RtsI18n.trf("gtnhrts.place.missing_item",
                            "Item %s not in inventory", projection.itemKey.displayName);
                    return Status.FAILED;
                }
                ProjectionManager.SupportAnchor support = ProjectionManager.findSupportFace(mc.theWorld, pos, projection.prototype);
                if (support == null) {
                    failureReason = RtsI18n.trf("gtnhrts.place.no_support",
                            "No adjacent solid support block at (%d,%d,%d)", pos.x, pos.y, pos.z);
                    return Status.FAILED;
                }
                ProjectionManager.SupportAnchor inPlaceSupport = resolveImmediateInPlaceSupport(mc, pos, support);
                if (inPlaceSupport != null) {
                    // Already within valid placement reach + unobstructed LOS + non-overlapping hitbox:
                    // place IMMEDIATELY on tick 1 without calling BaritoneEngine.setGoalAndPath!
                    phase = Phase.PLACING;
                    return tickPlacing(mc, pos, inPlaceSupport);
                }
                if (playerOverlapsTarget(mc, pos)) {
                    BlockPos3 clearVantage = findClosePlaceVantage(mc, pos, support);
                    if (clearVantage != null) {
                        BaritoneEngine.get().setGoalAndPath(Goals.block(clearVantage));
                        phase = Phase.WALKING;
                        return Status.RUNNING;
                    }
                }
                ForgeDirection pref = projection.getDesiredFacing();
                BaritoneEngine.get().setGoalAndPath(Goals.placeBlock(pos, pref));
                phase = Phase.WALKING;
                return Status.RUNNING;
            }

            case WALKING: {
                ProjectionManager.SupportAnchor primary = ProjectionManager.findSupportFace(mc.theWorld, pos, projection.prototype);
                ProjectionManager.SupportAnchor reachable = primary != null ? resolveImmediateInPlaceSupport(mc, pos, primary) : null;
                if (reachable != null) {
                    BaritoneEngine.get().cancel();
                    phase = Phase.PLACING;
                    return tickPlacing(mc, pos, reachable);
                }
                BaritoneEngine.State st = BaritoneEngine.get().getState();
                if (st == BaritoneEngine.State.ARRIVED) {
                    if (reachable != null) {
                        phase = Phase.PLACING;
                        return tickPlacing(mc, pos, reachable);
                    }
                    if (!triedRelaxedSide) {
                        triedRelaxedSide = true;
                        BaritoneEngine.get().setGoalAndPath(Goals.placeBlock(pos, ForgeDirection.UNKNOWN));
                        return Status.RUNNING;
                    }
                    if (!triedTightVantage && primary != null) {
                        // Bug #54: Goals.placeBlock can stop at dist ~4.2 on elevated floor (just outside 4.15 reach).
                        // Step to an exact walkable tile strictly inside reach and outside targetPos AABB!
                        triedTightVantage = true;
                        BlockPos3 vantage = findClosePlaceVantage(mc, pos, primary);
                        if (vantage != null) {
                            BaritoneEngine.get().setGoalAndPath(Goals.block(vantage));
                            return Status.RUNNING;
                        }
                    }
                    if (!triedScaffoldPath && com.gtnhrts.baritone.pathing.PathExecutor.hasScaffoldBlock(mc)) {
                        // Bug #12: Target is elevated or unreachable on foot -> retry with automatic pillaring/scaffolding!
                        triedScaffoldPath = true;
                        BaritoneEngine.get().setGoalAndPath(Goals.placeBlock(pos, ForgeDirection.UNKNOWN), false, true);
                        return Status.RUNNING;
                    }
                    failureReason = RtsI18n.trf("gtnhrts.place.out_of_reach",
                            "Arrived near (%d,%d,%d) but cannot reach placement face", pos.x, pos.y, pos.z);
                    return Status.FAILED;
                }
                if (st == BaritoneEngine.State.FAILED) {
                    if (!triedRelaxedSide && projection.getDesiredFacing() != ForgeDirection.UNKNOWN) {
                        triedRelaxedSide = true;
                        BaritoneEngine.get().setGoalAndPath(Goals.placeBlock(pos, ForgeDirection.UNKNOWN));
                        return Status.RUNNING;
                    }
                    if (!triedScaffoldPath && com.gtnhrts.baritone.pathing.PathExecutor.hasScaffoldBlock(mc)) {
                        // Bug #12: Normal walking path failed -> automatically pillar/scaffold up to reach target!
                        triedScaffoldPath = true;
                        BaritoneEngine.get().setGoalAndPath(Goals.placeBlock(pos, ForgeDirection.UNKNOWN), false, true);
                        return Status.RUNNING;
                    }
                    failureReason = RtsI18n.trf("gtnhrts.place.path_failed",
                            "Cannot path to placement site (%d,%d,%d): %s",
                            pos.x, pos.y, pos.z, BaritoneEngine.get().getLastFailureReason());
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case PLACING: {
                return tickPlacing(mc, pos, null);
            }

            case VERIFYING: {
                boolean matched = projection.prototype != null
                        && ProjectionManager.matchesWorldBlock(mc.theWorld, pos, projection.prototype);
                Block nowBlock = mc.theWorld.getBlock(pos.x, pos.y, pos.z);
                boolean appeared = matched || (nowBlock != null && !nowBlock.isAir(mc.theWorld, pos.x, pos.y, pos.z)
                        && !nowBlock.isReplaceable(mc.theWorld, pos.x, pos.y, pos.z));
                if (appeared) {
                    if (matched) {
                        GtnhRtsMod.LOG.info("[BlockPlace] Verified legit placement of {} @{}", projection.itemKey.displayName, pos);
                    }
                    ProjectionManager.triggerConfirmAnim(pos, projection.prototype);
                    // Bug #92b + #98: Wait 4 ticks for GT5u's server-to-client mFacing packet to sync BEFORE reading
                    // getFrontFacing() (otherwise freshly spawned client TE defaults to DOWN(0) and tricks desired=DOWN!).
                    if (projection.getDesiredFacing() != ForgeDirection.UNKNOWN
                            && isGtOrientableHatchOrController(mc, pos)) {
                        orientAttempts = 0;
                        orientWaitTicks = 4;
                        phase = Phase.ORIENTING;
                        return Status.RUNNING;
                    }
                    return Status.DONE;
                }
                verifyTicks++;
                if (verifyTicks >= 8) {
                    placeRetries++;
                    if (placeRetries >= MAX_PLACE_RETRIES) {
                        failureReason = RtsI18n.trf("gtnhrts.place.verify_failed",
                                "Placement of %s @(%d,%d,%d) was rejected by server",
                                projection.itemKey.displayName, pos.x, pos.y, pos.z);
                        return Status.FAILED;
                    }
                    // Step slightly away if overlapping hitbox, otherwise retry
                    phase = Phase.PLACING;
                }
                return Status.RUNNING;
            }

            case ORIENTING: {
                ForgeDirection desired = projection.getDesiredFacing();
                if (orientWaitTicks > 0) {
                    orientWaitTicks--;
                    return Status.RUNNING;
                }
                if (!needsGtHatchWrenchOrient(mc, pos, desired)) {
                    return Status.DONE;
                }
                if (orientAttempts >= 3) {
                    GtnhRtsMod.LOG.warn("[BlockPlace] Could not wrench-orient {} @{} to {} after 3 attempts; continuing",
                            projection.itemKey.displayName, pos, desired);
                    return Status.DONE;
                }
                if (!WrenchConnectAction.equipTool(mc, false)) {
                    GtnhRtsMod.LOG.info("[BlockPlace] No GT Wrench in inventory to orient {} @{} to {}; continuing",
                            projection.itemKey.displayName, pos, desired);
                    return Status.DONE;
                }
                WrenchConnectAction.ClickTarget click = WrenchConnectAction.findWrenchClickTarget(mc, pos, desired);
                if (click == null) {
                    return Status.DONE;
                }
                EntityPlayerSP player = mc.thePlayer;
                Vec3 eye = InputOverrideHandler.getEyePosition(player);
                Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                        click.hitVec.xCoord, click.hitVec.yCoord, click.hitVec.zCoord);
                player.rotationYaw = rot.yaw;
                player.rotationPitch = rot.pitch;
                if (mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                            rot.yaw, rot.pitch, player.onGround));
                }
                ItemStack held = player.getCurrentEquippedItem();
                boolean ok = mc.playerController.onPlayerRightClick(
                        player, mc.theWorld, held,
                        pos.x, pos.y, pos.z,
                        click.clickedFace.ordinal(), click.hitVec);
                if (ok) player.swingItem();
                orientAttempts++;
                orientWaitTicks = 4;
                GtnhRtsMod.LOG.info("[BlockPlace] Wrench-orienting {} @{} -> {} (attempt {}, ok={})",
                        projection.itemKey.displayName, pos, desired, orientAttempts, ok);
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private Status tickPlacing(Minecraft mc, BlockPos3 pos, ProjectionManager.SupportAnchor preVerifiedSupport) {
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
        if (swapWaitTicks > 0) {
            swapWaitTicks--;
            return Status.RUNNING;
        }
        int equipRes = equipItemToHotbar(mc);
        if (equipRes < 0) {
            failureReason = RtsI18n.trf("gtnhrts.place.missing_item",
                    "Item %s not in inventory", projection.itemKey.displayName);
            return Status.FAILED;
        }
        if (equipRes == 1) {
            swapRetries++;
            if (swapRetries > 6) {
                failureReason = RtsI18n.trf("gtnhrts.place.swap_failed",
                        "Failed to swap %s into hotbar", projection.itemKey.displayName);
                return Status.FAILED;
            }
            // Wait 2 ticks after hotbar-swap windowClick so integrated/remote server syncs the newly equipped block!
            swapWaitTicks = 2;
            return Status.RUNNING;
        }
        swapRetries = 0;
        ProjectionManager.SupportAnchor support = preVerifiedSupport;
        if (support == null) {
            ProjectionManager.SupportAnchor primary = ProjectionManager.findSupportFace(mc.theWorld, pos, projection.prototype);
            if (primary == null) {
                failureReason = RtsI18n.trf("gtnhrts.place.no_support",
                        "No adjacent solid support block at (%d,%d,%d)", pos.x, pos.y, pos.z);
                return Status.FAILED;
            }
            support = resolveImmediateInPlaceSupport(mc, pos, primary);
        }
        if (support == null) {
            BaritoneEngine.get().setGoalAndPath(Goals.placeBlock(pos, ForgeDirection.UNKNOWN));
            phase = Phase.WALKING;
            return Status.RUNNING;
        }

        executeVanillaPlace(mc, support);
        verifyTicks = 0;
        phase = Phase.VERIFYING;
        return Status.RUNNING;
    }

    /** Pure-Java headless-testable vantage tile filter avoiding player AABB self-overlap deadlocks. */
    public static final class VantageLogic {
        private VantageLogic() {}

        public static boolean candidateOverlapsTarget(int sx, int sy, int sz, int tx, int ty, int tz) {
            return sx == tx && sz == tz && (sy == ty || sy + 1 == ty);
        }

        /**
         * When the player's 0.6-wide AABB currently intersects {@code targetPos} while standing near the edge
         * of an adjacent block, never re-select the player's current integer feet tile (which causes Baritone's
         * {@code GoalBlock(feet)} to report instant {@code ARRIVED} without moving the player clear).
         */
        public static boolean shouldExcludeFeetTile(boolean playerCurrentlyOverlapsTarget,
                                                    int sx, int sy, int sz,
                                                    int feetX, int feetY, int feetZ) {
            return playerCurrentlyOverlapsTarget && sx == feetX && sy == feetY && sz == feetZ;
        }

        /**
         * Pure headless check whether tick-1 in-place placement may fire immediately without invoking
         * {@code BaritoneEngine.setGoalAndPath}.
         */
        public static boolean shouldPlaceImmediatelyOnTick1(boolean canPlaceInPlace, int inventorySlot) {
            return canPlaceInPlace && inventorySlot >= 0 && inventorySlot < 9;
        }
    }

    private static boolean playerOverlapsTarget(Minecraft mc, BlockPos3 targetPos) {
        EntityPlayerSP player = mc != null ? mc.thePlayer : null;
        if (player == null || targetPos == null || player.boundingBox == null) return false;
        AxisAlignedBB targetBox = AxisAlignedBB.getBoundingBox(
                targetPos.x, targetPos.y, targetPos.z,
                targetPos.x + 1.0, targetPos.y + 1.0, targetPos.z + 1.0);
        return player.boundingBox.intersectsWith(targetBox);
    }

    private ProjectionManager.SupportAnchor resolveImmediateInPlaceSupport(
            Minecraft mc, BlockPos3 targetPos, ProjectionManager.SupportAnchor primarySupport) {
        if (playerOverlapsTarget(mc, targetPos)) {
            return null;
        }
        if (primarySupport != null && canPlaceFromCurrentPosition(mc, targetPos, primarySupport)) {
            return primarySupport;
        }
        List<ProjectionManager.SupportAnchor> allSupports =
                ProjectionManager.findAllSupportFaces(mc.theWorld, targetPos, projection.prototype);
        for (ProjectionManager.SupportAnchor alt : allSupports) {
            if (alt != null && canPlaceFromCurrentPosition(mc, targetPos, alt)) {
                return alt;
            }
        }
        return null;
    }

    private static boolean hasPlacementLineOfSight(Minecraft mc, Vec3 eye, BlockPos3 targetPos,
                                                   ProjectionManager.SupportAnchor support) {
        if (mc == null || mc.theWorld == null || eye == null || targetPos == null || support == null) {
            return false;
        }
        ForgeDirection faceDir = ForgeDirection.getOrientation(support.sideHit);
        Vec3 hitVec = computeFaceHitVec(support);
        // World.rayTraceBlocks mutates its start Vec3 in MC 1.7.10 — always pass a defensive copy!
        Vec3 start1 = Vec3.createVectorHelper(eye.xCoord, eye.yCoord, eye.zCoord);
        Vec3 faceProbe = Vec3.createVectorHelper(
                hitVec.xCoord + faceDir.offsetX * 0.03D,
                hitVec.yCoord + faceDir.offsetY * 0.03D,
                hitVec.zCoord + faceDir.offsetZ * 0.03D);
        MovingObjectPosition mop1 = mc.theWorld.rayTraceBlocks(start1, faceProbe, false);
        if (mop1 == null) {
            return true;
        }
        if (mop1.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK) {
            if (mop1.blockX == targetPos.x && mop1.blockY == targetPos.y && mop1.blockZ == targetPos.z) {
                return true;
            }
            if (mop1.blockX == support.supportPos.x
                    && mop1.blockY == support.supportPos.y
                    && mop1.blockZ == support.supportPos.z
                    && mop1.sideHit == support.sideHit) {
                return true;
            }
        }
        // Fallback for elevated ledges where targetPos interior itself is directly visible over the support lip
        Vec3 start2 = Vec3.createVectorHelper(eye.xCoord, eye.yCoord, eye.zCoord);
        Vec3 targetCenter = Vec3.createVectorHelper(targetPos.x + 0.5D, targetPos.y + 0.5D, targetPos.z + 0.5D);
        MovingObjectPosition mop2 = mc.theWorld.rayTraceBlocks(start2, targetCenter, false);
        return mop2 == null || (mop2.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                && mop2.blockX == targetPos.x && mop2.blockY == targetPos.y && mop2.blockZ == targetPos.z);
    }

    private boolean canPlaceFromCurrentPosition(Minecraft mc, BlockPos3 targetPos, ProjectionManager.SupportAnchor support) {
        EntityPlayerSP player = mc.thePlayer;
        if (player == null || support == null) return false;

        // 1. Player bounding box must NOT intersect target block AABB (MC blocks placing solid inside player!)
        if (playerOverlapsTarget(mc, targetPos)) {
            return false;
        }

        // 2. Support click point must be within legitimate vanilla block reach + unobstructed LOS
        double reach = Math.max(3.5, (mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5) - 0.35);
        Vec3 eye = InputOverrideHandler.getEyePosition(player);
        Vec3 hitVec = computeFaceHitVec(support);
        double feetY = player.boundingBox != null ? player.boundingBox.minY : (player.posY - player.yOffset);
        double eyeHeight = eye.yCoord - feetY;
        if (!ProjectionMath.canPlaceImmediatelyInPlace(
                eye.xCoord, feetY, eye.zCoord, eyeHeight,
                targetPos.x, targetPos.y, targetPos.z,
                hitVec.xCoord, hitVec.yCoord, hitVec.zCoord,
                reach, true)) {
            return false;
        }
        return hasPlacementLineOfSight(mc, eye, targetPos, support);
    }

    private static BlockPos3 findClosePlaceVantage(Minecraft mc, BlockPos3 targetPos, ProjectionManager.SupportAnchor support) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || support == null) return null;
        double reach = Math.max(3.4, (mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5) - 0.55);
        double reachSq = reach * reach;
        Vec3 hitVec = computeFaceHitVec(support);
        BlockPos3 feet = new BlockPos3(
                (int) Math.floor(mc.thePlayer.posX),
                (int) Math.floor(mc.thePlayer.posY),
                (int) Math.floor(mc.thePlayer.posZ));
        boolean currentlyOverlapping = playerOverlapsTarget(mc, targetPos);
        BlockPos3 best = null;
        int bestDistSq = Integer.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = -4; dy <= 2; dy++) {
                    int sx = targetPos.x + dx;
                    int sy = targetPos.y + dy;
                    int sz = targetPos.z + dz;
                    if (sy < 1 || sy > 253) continue;
                    // Never stand overlapping targetPos (feet or head)
                    if (VantageLogic.candidateOverlapsTarget(sx, sy, sz, targetPos.x, targetPos.y, targetPos.z)) continue;
                    // Never re-select current feet tile when player AABB currently intersects targetPos!
                    if (VantageLogic.shouldExcludeFeetTile(currentlyOverlapping, sx, sy, sz, feet.x, feet.y, feet.z)) continue;
                    // Must be walkable: solid floor at sy-1, passable at sy & sy+1
                    Block below = mc.theWorld.getBlock(sx, sy - 1, sz);
                    if (below == null || below.isAir(mc.theWorld, sx, sy - 1, sz) || below.getMaterial().isLiquid()) continue;
                    Block b0 = mc.theWorld.getBlock(sx, sy, sz);
                    Block b1 = mc.theWorld.getBlock(sx, sy + 1, sz);
                    if (b0 != null && !b0.isAir(mc.theWorld, sx, sy, sz) && b0.getMaterial().blocksMovement()) continue;
                    if (b1 != null && !b1.isAir(mc.theWorld, sx, sy + 1, sz) && b1.getMaterial().blocksMovement()) continue;
                    double ex = sx + 0.5;
                    double ey = sy + 1.62;
                    double ez = sz + 0.5;
                    double ddx = hitVec.xCoord - ex;
                    double ddy = hitVec.yCoord - ey;
                    double ddz = hitVec.zCoord - ez;
                    if (ddx * ddx + ddy * ddy + ddz * ddz > reachSq) continue;
                    int playerDistSq = (sx - feet.x) * (sx - feet.x) + (sy - feet.y) * (sy - feet.y) + (sz - feet.z) * (sz - feet.z);
                    if (playerDistSq < bestDistSq) {
                        bestDistSq = playerDistSq;
                        best = new BlockPos3(sx, sy, sz);
                    }
                }
            }
        }
        return best;
    }

    private void executeVanillaPlace(Minecraft mc, ProjectionManager.SupportAnchor support) {
        EntityPlayerSP player = mc.thePlayer;
        Vec3 eye = InputOverrideHandler.getEyePosition(player);
        Vec3 hitVec = computeFaceHitVec(support);
        Rotation lookAtFace = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                hitVec.xCoord, hitVec.yCoord, hitVec.zCoord);

        // If a specific horizontal machine facing was requested, orient player yaw so GT/vanilla
        // directional blocks face the exact requested side when placed, and keep pitch moderate
        // so 6-way directional blocks do not accidentally face UP/DOWN.
        float placeYaw = lookAtFace.yaw;
        float placePitch = lookAtFace.pitch;
        ForgeDirection desired = projection.getDesiredFacing();
        if (desired != null && desired != ForgeDirection.UNKNOWN) {
            if (desired.offsetY == 0) {
                placeYaw = GhostProjection.playerYawForMachineFacing(desired);
                placePitch = Math.max(-35.0F, Math.min(35.0F, placePitch));
            } else if (desired == ForgeDirection.UP) {
                placePitch = 75.0F;
            } else if (desired == ForgeDirection.DOWN) {
                placePitch = -75.0F;
            }
        }
        player.rotationYaw = placeYaw;
        player.rotationPitch = placePitch;

        // Sync look rotation to server right before right-click so server reads exact facing yaw
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                    placeYaw, placePitch, player.onGround));
        }

        // If support block has a TileEntity or is interactive (chest, workbench, GT machine),
        // legitimately crouch-click so we place against it instead of opening its GUI!
        boolean needSneak = shouldSneakForSupport(mc, support.supportPos);
        if (needSneak && !player.isSneaking() && mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new C0BPacketEntityAction(player, 1));
        }

        ItemStack held = player.getCurrentEquippedItem();
        boolean placed = mc.playerController.onPlayerRightClick(
                player, mc.theWorld, held,
                support.supportPos.x, support.supportPos.y, support.supportPos.z,
                support.sideHit, hitVec);
        if (placed) {
            player.swingItem();
        }

        if (needSneak && !player.isSneaking() && mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new C0BPacketEntityAction(player, 2));
        }
    }

    private static boolean isGtOrientableHatchOrController(Minecraft mc, BlockPos3 pos) {
        if (mc == null || mc.theWorld == null) return false;
        try {
            TileEntity te = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            if (!(te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity)) return false;
            gregtech.api.interfaces.metatileentity.IMetaTileEntity mte =
                    ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) te).getMetaTileEntity();
            if (mte == null) return false;
            if (mte instanceof gregtech.api.metatileentity.implementations.MTEBasicMachine) return false;
            if (mte instanceof gregtech.api.interfaces.metatileentity.IConnectable) return false;
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean needsGtHatchWrenchOrient(Minecraft mc, BlockPos3 pos, ForgeDirection desired) {
        if (mc == null || mc.theWorld == null || desired == null || desired == ForgeDirection.UNKNOWN) return false;
        try {
            TileEntity te = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            if (!(te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity)) return false;
            gregtech.api.interfaces.tileentity.IGregTechTileEntity gte =
                    (gregtech.api.interfaces.tileentity.IGregTechTileEntity) te;
            gregtech.api.interfaces.metatileentity.IMetaTileEntity mte = gte.getMetaTileEntity();
            if (mte == null) return false;
            // Only wrench-orient hatches & multiblock controllers (NOT singleblocks where non-sneak wrench changes output face, and NOT pipes/cables!)
            if (mte instanceof gregtech.api.metatileentity.implementations.MTEBasicMachine) return false;
            if (mte instanceof gregtech.api.interfaces.metatileentity.IConnectable) return false;
            return gte.getFrontFacing() != desired && gte.isValidFacing(desired);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean shouldSneakForSupport(Minecraft mc, BlockPos3 supportPos) {
        TileEntity te = mc.theWorld.getTileEntity(supportPos.x, supportPos.y, supportPos.z);
        if (te != null) return true;
        Block b = mc.theWorld.getBlock(supportPos.x, supportPos.y, supportPos.z);
        if (b == null) return false;
        String cls = b.getClass().getSimpleName().toLowerCase();
        return cls.contains("workbench") || cls.contains("craft") || cls.contains("chest")
                || cls.contains("furnace") || cls.contains("door") || cls.contains("trapdoor")
                || cls.contains("gate") || cls.contains("anvil") || cls.contains("button")
                || cls.contains("lever") || cls.contains("machine");
    }

    private static Vec3 computeFaceHitVec(ProjectionManager.SupportAnchor support) {
        BlockPos3 s = support.supportPos;
        ForgeDirection faceDir = ForgeDirection.getOrientation(support.sideHit);
        double hx = s.x + 0.5 + faceDir.offsetX * 0.5;
        double hy = s.y + 0.5 + faceDir.offsetY * 0.5;
        double hz = s.z + 0.5 + faceDir.offsetZ * 0.5;
        return Vec3.createVectorHelper(hx, hy, hz);
    }

    private int findItemSlotInInventory(EntityPlayerSP player) {
        if (player == null || player.inventory == null) return -1;
        // Prefer hotbar first
        for (int i = 0; i < 9; i++) {
            ItemStack st = player.inventory.mainInventory[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, projection.itemKey)) {
                return i;
            }
        }
        for (int i = 9; i < 36; i++) {
            ItemStack st = player.inventory.mainInventory[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, projection.itemKey)) {
                return i;
            }
        }
        return -1;
    }

    /** Returns -1 if missing, 0 if already in hotbar and selected, 1 if swapped from main inventory (needs sync wait). */
    private int equipItemToHotbar(Minecraft mc) {
        EntityPlayerSP player = mc.thePlayer;
        int invIdx = findItemSlotInInventory(player);
        if (invIdx < 0) return -1;
        if (invIdx < 9) {
            player.inventory.currentItem = invIdx;
            mc.playerController.updateController();
            return 0;
        }
        // Pick an empty hotbar slot if available, otherwise slot 8
        int hotbarSlot = TARGET_HOTBAR_SLOT;
        for (int i = 8; i >= 0; i--) {
            if (player.inventory.mainInventory[i] == null) {
                hotbarSlot = i;
                break;
            }
        }
        // Bug #55: Resolve actual ContainerPlayer slotNumber (handles modded extra slots + mode-0 pickup fallback!)
        com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, invIdx, hotbarSlot, swapRetries >= 2);
        return 1;
    }

    @Override
    public String getStatusText() {
        switch (phase) {
            case WALKING:
                return RtsI18n.trf("gtnhrts.action.walking_place", "Walking to place %s @%s",
                        projection.itemKey.displayName, projection.pos);
            case PLACING:
            case VERIFYING:
                return RtsI18n.trf("gtnhrts.action.placing", "Placing %s @%s",
                        projection.itemKey.displayName, projection.pos);
            default:
                return RtsI18n.trf("gtnhrts.action.preparing_place", "Preparing to place %s",
                        projection.itemKey.displayName);
        }
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        BaritoneEngine.get().cancel();
    }
}
