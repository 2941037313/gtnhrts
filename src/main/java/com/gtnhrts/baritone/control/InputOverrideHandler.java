package com.gtnhrts.baritone.control;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Rotation;
import com.gtnhrts.mixins.MixinPlayerControllerMP;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.item.ItemStack;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MovementInput;
import net.minecraft.util.MovementInputFromOptions;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.EnumMap;
import java.util.Map;

/**
 * Legit 1.7.10 player input, look, block breaking, and block interaction controller.
 * Never teleports or bypasses reach; all actions flow through standard MovementInput & PlayerControllerMP.
 */
public final class InputOverrideHandler {
    public enum Input {
        MOVE_FORWARD,
        MOVE_BACK,
        MOVE_LEFT,
        MOVE_RIGHT,
        JUMP,
        SNEAK,
        SPRINT,
        CLICK_LEFT,
        CLICK_RIGHT
    }

    private final Map<Input, Boolean> forcedInputs = new EnumMap<>(Input.class);
    private Rotation lookTarget;
    private Rotation visualWalkTarget;
    private Rotation savedRotation;
    private boolean silentLook;
    private boolean smoothWalkMode;
    private boolean didBreakLastTick;
    private int breakingX = Integer.MIN_VALUE;
    private int breakingY = Integer.MIN_VALUE;
    private int breakingZ = Integer.MIN_VALUE;
    private int rightClickCooldown;
    private boolean boostKeyResolved;
    private Object cachedBoostKey;

    public InputOverrideHandler() {
        BaritoneHookBridge.setPlayerUpdateCallbacks(this::onPrePlayerUpdate, this::onPostPlayerUpdate);
    }

    public void setInput(Input input, boolean state) {
        if (state) {
            forcedInputs.put(input, Boolean.TRUE);
        } else {
            forcedInputs.remove(input);
        }
    }

    public boolean isForced(Input input) {
        return Boolean.TRUE.equals(forcedInputs.get(input));
    }

    public void clearAllKeys() {
        forcedInputs.clear();
        BaritoneHookBridge.clearForcedKeys();
    }

    public void setLookTarget(Rotation target, boolean silent) {
        this.lookTarget = target;
        this.visualWalkTarget = null;
        this.silentLook = silent;
        this.smoothWalkMode = false;
    }

    /**
     * Sets an exact physics movement heading ({@code exactMoveTarget}, applied to {@code moveFlying}/{@code jump})
     * paired with a stabilized look-ahead visual camera target ({@code visualTarget}) that glides smoothly
     * without 20Hz snaps or &plusmn;180&deg; North wraparound flashes.
     */
    public void setWalkLookTarget(Rotation exactMoveTarget, Rotation visualTarget, boolean freeLookSilent) {
        this.lookTarget = exactMoveTarget;
        this.visualWalkTarget = visualTarget != null ? visualTarget : exactMoveTarget;
        this.silentLook = freeLookSilent;
        this.smoothWalkMode = true;
    }

    public void clearLookTarget() {
        this.lookTarget = null;
        this.visualWalkTarget = null;
        this.smoothWalkMode = false;
        BaritoneHookBridge.setOverrideMoveYaw(null);
    }

    public void stopAll(Minecraft mc) {
        clearAllKeys();
        clearLookTarget();
        stopBreaking(mc);
        BaritoneHookBridge.setActive(false);
        if (mc != null && mc.thePlayer != null && mc.thePlayer.movementInput instanceof BotMovementInput) {
            mc.thePlayer.movementInput = new MovementInputFromOptions(mc.gameSettings);
        }
    }

    /**
     * Returns the player's integer feet block position in MC 1.7.10.
     * IMPORTANT: In 1.7.10 client EntityPlayerSP, posY is eye height; boundingBox.minY is feet Y.
     * Snaps grounded half-slabs / soul-sand / chests (frac >= 0.48) via floor(feetY + 0.52) so start node is never inside a slab!
     */
    public static BlockPos3 getPlayerFeet(EntityPlayerSP player) {
        double feetY = player.boundingBox != null ? player.boundingBox.minY : (player.posY - player.yOffset);
        return new BlockPos3(
                (int) Math.floor(player.posX),
                com.gtnhrts.baritone.pathing.MobilityMath.computeFeetBlockY(feetY, player.onGround),
                (int) Math.floor(player.posZ)
        );
    }

    public static Vec3 getEyePosition(EntityPlayerSP player) {
        // On 1.7.10 client EntityPlayerSP, posY is already eye level (minY + 1.62)
        double feetY = player.boundingBox != null ? player.boundingBox.minY : (player.posY - player.yOffset);
        double eyeHeight = player.isSneaking() ? 1.54 : 1.62;
        return Vec3.createVectorHelper(player.posX, feetY + eyeHeight, player.posZ);
    }

    public static MovingObjectPosition rayTraceFromPlayer(Minecraft mc, Rotation rot, double reach) {
        EntityPlayerSP player = mc.thePlayer;
        if (player == null || mc.theWorld == null) return null;
        return rayTraceFromEye(mc.theWorld, getEyePosition(player), rot, reach);
    }

    public static MovingObjectPosition rayTraceFromEye(net.minecraft.world.World world, Vec3 start, Rotation rot, double reach) {
        return rayTraceFromEye(world, start, rot, reach, false);
    }

    public static MovingObjectPosition rayTraceFromEye(net.minecraft.world.World world, Vec3 start, Rotation rot,
                                                       double reach, boolean stopOnLiquid) {
        if (world == null || start == null || rot == null) return null;
        double yawRad = Math.toRadians(rot.yaw);
        double pitchRad = Math.toRadians(rot.pitch);
        double cosPitch = Math.cos(pitchRad);
        double lookX = -Math.sin(yawRad) * cosPitch;
        double lookY = -Math.sin(pitchRad);
        double lookZ = Math.cos(yawRad) * cosPitch;
        // CRITICAL MC 1.7.10 fix: World.rayTraceBlocks mutates its first Vec3 argument in place!
        // Without copying `start`, a blocked first offset overwrites `eye` and poisons every remaining offset!
        Vec3 startCopy = Vec3.createVectorHelper(start.xCoord, start.yCoord, start.zCoord);
        Vec3 end = Vec3.createVectorHelper(
                start.xCoord + lookX * reach,
                start.yCoord + lookY * reach,
                start.zCoord + lookZ * reach);
        return world.rayTraceBlocks(startCopy, end, stopOnLiquid);
    }

    /** Ranked unobstructed line-of-sight vantage plan for first-try composite pathing + sequential fallbacks. */
    public static final class VantagePlan {
        public final java.util.List<BlockPos3> primaryCompositeVantages;
        public final java.util.List<BlockPos3> allRankedVantages;

        public VantagePlan(java.util.List<BlockPos3> primaryCompositeVantages,
                           java.util.List<BlockPos3> allRankedVantages) {
            this.primaryCompositeVantages = primaryCompositeVantages;
            this.allRankedVantages = allRankedVantages;
        }
    }

    /**
     * Finds the nearest walkable standing block within vanilla reach of {@code target} whose eye position
     * has an unobstructed raytrace line-of-sight to {@code target}. Solves piped/cabled GT factories where
     * cardinal adjacent tiles have overhead pipes at head height while diagonal/stepped tiles can reach cleanly!
     */
    public static BlockPos3 findBestLineOfSightStandPos(Minecraft mc, BlockPos3 target) {
        return findBestLineOfSightStandPos(mc, target, false);
    }

    public static BlockPos3 findBestLineOfSightStandPos(Minecraft mc, BlockPos3 target, boolean excludeCurrentFeet) {
        java.util.List<BlockPos3> cands = findLineOfSightStandCandidates(mc, target, excludeCurrentFeet, null);
        return cands.isEmpty() ? null : cands.get(0);
    }

    public static java.util.List<BlockPos3> findLineOfSightStandCandidates(Minecraft mc, BlockPos3 target, boolean excludeCurrentFeet) {
        return findLineOfSightStandCandidates(mc, target, excludeCurrentFeet, null);
    }

    public static java.util.List<BlockPos3> findLineOfSightStandCandidates(Minecraft mc,
                                                                           BlockPos3 target,
                                                                           boolean excludeCurrentFeet,
                                                                           BlockPos3 nextTargetHint) {
        return computeLineOfSightVantagePlan(mc, target, excludeCurrentFeet, nextTargetHint).allRankedVantages;
    }

    /**
     * Computes unobstructed LOS stand candidates within {@code reach - 0.45} around {@code target},
     * strongly rewarding shared-LOS "sweet-spot" tiles that also reach {@code nextTargetHint} without moving!
     */
    public static VantagePlan computeLineOfSightVantagePlan(Minecraft mc,
                                                            BlockPos3 target,
                                                            boolean excludeCurrentFeet,
                                                            BlockPos3 nextTargetHint) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || target == null) {
            return new VantagePlan(java.util.Collections.emptyList(), java.util.Collections.emptyList());
        }
        net.minecraft.world.World world = mc.theWorld;
        if (!world.blockExists(target.x, target.y, target.z)) {
            return new VantagePlan(java.util.Collections.emptyList(), java.util.Collections.emptyList());
        }
        double rawReach = mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5D;
        double reach = Math.max(3.3D, rawReach - 0.45D);
        BlockPos3 playerFeet = getPlayerFeet(mc.thePlayer);
        ForgeDirection termFace = null;
        try {
            termFace = com.gtnhrts.compat.UnifiedStorageBridge.findTerminalPartDirection(
                    world.getTileEntity(target.x, target.y, target.z));
        } catch (Throwable ignored) {}
        boolean nextHintLoaded = nextTargetHint != null
                && !nextTargetHint.equals(target)
                && world.blockExists(nextTargetHint.x, nextTargetHint.y, nextTargetHint.z);

        java.util.List<Object[]> scored = new java.util.ArrayList<>();
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                if (dx * dx + dz * dz > 16) continue;
                for (int dy = -5; dy <= 2; dy++) {
                    int sx = target.x + dx;
                    int sy = target.y + dy;
                    int sz = target.z + dz;
                    if (sy < 1 || sy > 253) continue;
                    if (excludeCurrentFeet && sx == playerFeet.x && sy == playerFeet.y && sz == playerFeet.z) continue;
                    if (sx == target.x && sz == target.z && (sy == target.y || sy + 1 == target.y)) continue;
                    if (!isStandableTile(world, sx, sy, sz)) continue;

                    double standFeetY = resolveStandSurfaceY(world, sx, sy, sz);
                    Vec3 eye = Vec3.createVectorHelper(sx + 0.5, standFeetY + 1.62, sz + 0.5);
                    if (findReachableBlockHitFrom(world, eye, target, reach) == null) continue;

                    // Count accessible same-level exits to avoid isolated perched tops or 1x1 pits
                    int exits = 0;
                    int[][] card = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                    for (int[] c : card) {
                        int nx = sx + c[0], nz = sz + c[1];
                        if (isStandableTile(world, nx, sy, nz)
                                || isStandableTile(world, nx, sy - 1, nz)
                                || isStandableTile(world, nx, sy + 1, nz)) {
                            exits++;
                        }
                    }

                    BlockPos3 candPos = new BlockPos3(sx, sy, sz);
                    boolean sharedLosToNext = false;
                    if (nextHintLoaded && candPos.distSq(nextTargetHint) <= 25.0D) {
                        sharedLosToNext = findReachableBlockHitFrom(world, eye, nextTargetHint, reach) != null;
                    }

                    double score = com.gtnhrts.baritone.pathing.MobilityMath.scoreVantageCandidate(
                            candPos,
                            target,
                            playerFeet,
                            exits,
                            termFace != null ? termFace.offsetX : 0,
                            termFace != null ? termFace.offsetZ : 0,
                            termFace != null,
                            nextTargetHint,
                            sharedLosToNext
                    );
                    scored.add(new Object[]{score, candPos});
                }
            }
        }
        scored.sort(java.util.Comparator.comparingDouble(a -> (Double) a[0]));
        int limit = Math.min(10, scored.size());
        java.util.List<BlockPos3> sortedPositions = new java.util.ArrayList<>(limit);
        java.util.List<Double> sortedScores = new java.util.ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            sortedScores.add((Double) scored.get(i)[0]);
            sortedPositions.add((BlockPos3) scored.get(i)[1]);
        }
        java.util.List<BlockPos3> primary = com.gtnhrts.baritone.pathing.MobilityMath.selectPrimaryCompositeVantages(
                sortedPositions, sortedScores, 8);
        return new VantagePlan(primary, sortedPositions);
    }

    public static double resolveStandSurfaceY(net.minecraft.world.World world, int x, int y, int z) {
        try {
            net.minecraft.block.Block floor = world.getBlock(x, y - 1, z);
            if (floor != null) {
                floor.setBlockBoundsBasedOnState(world, x, y - 1, z);
                double top = floor.getBlockBoundsMaxY();
                if (top >= 0.45D && top <= 1.05D) {
                    return (y - 1) + top;
                }
            }
        } catch (Throwable ignored) {}
        return y;
    }

    public static boolean isStandableTile(net.minecraft.world.World world, int x, int y, int z) {
        if (world == null || y < 1 || y > 253 || !world.blockExists(x, y, z)) return false;
        net.minecraft.block.Block floor = world.getBlock(x, y - 1, z);
        if (floor == null || floor == net.minecraft.init.Blocks.air) return false;
        if (isDangerousStandBlock(floor)) return false;
        if (floor instanceof net.minecraft.block.BlockFence
                || floor instanceof net.minecraft.block.BlockWall
                || floor instanceof net.minecraft.block.BlockFenceGate) {
            return false;
        }
        net.minecraft.block.material.Material floorMat = floor.getMaterial();
        if (floorMat == null
                || floorMat == net.minecraft.block.material.Material.air
                || floorMat == net.minecraft.block.material.Material.water
                || floorMat == net.minecraft.block.material.Material.lava
                || floorMat == net.minecraft.block.material.Material.fire
                || floorMat == net.minecraft.block.material.Material.portal) {
            return false;
        }
        try {
            floor.setBlockBoundsBasedOnState(world, x, y - 1, z);
            if (floor.getBlockBoundsMaxY() > 1.05D) {
                return false;
            }
        } catch (Throwable ignored) {}
        if (!(floor instanceof net.minecraft.block.BlockSlab)
                && !(floor instanceof net.minecraft.block.BlockStairs)
                && !floorMat.blocksMovement()) {
            return false;
        }
        return isPassableStandSpace(world, x, y, z) && isPassableStandSpace(world, x, y + 1, z);
    }

    public static boolean isPassableStandSpace(net.minecraft.world.World world, int x, int y, int z) {
        net.minecraft.block.Block b = world.getBlock(x, y, z);
        if (b == null || b == net.minecraft.init.Blocks.air) return true;
        if (isDangerousStandBlock(b)) return false;
        if (b instanceof net.minecraft.block.BlockFence
                || b instanceof net.minecraft.block.BlockWall
                || b instanceof net.minecraft.block.BlockFenceGate) {
            return false;
        }
        net.minecraft.block.material.Material mat = b.getMaterial();
        if (mat == net.minecraft.block.material.Material.carpet || b == net.minecraft.init.Blocks.snow_layer) {
            return world.getBlockMetadata(x, y, z) <= 2;
        }
        if (mat != null && mat.blocksMovement()) {
            return false;
        }
        try {
            int meta = world.getBlockMetadata(x, y, z);
            if (b.hasTileEntity(meta) && b.getCollisionBoundingBoxFromPool(world, x, y, z) != null) {
                return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
        return true;
    }

    private static boolean isDangerousStandBlock(net.minecraft.block.Block b) {
        if (b == null) return false;
        net.minecraft.block.material.Material m = b.getMaterial();
        return m == net.minecraft.block.material.Material.lava
                || m == net.minecraft.block.material.Material.fire
                || m == net.minecraft.block.material.Material.portal
                || b == net.minecraft.init.Blocks.cactus
                || b == net.minecraft.init.Blocks.web
                || b == net.minecraft.init.Blocks.fire
                || b == net.minecraft.init.Blocks.portal
                || b == net.minecraft.init.Blocks.end_portal;
    }

    /** Pure testable helper (Bug #90): checks whether an eye position & hit point properly target an AE2 CableBus Terminal panel face. */
    public static boolean isValidAe2TerminalPanelHit(double eyeX, double eyeY, double eyeZ,
                                                     int bx, int by, int bz,
                                                     double hitX, double hitY, double hitZ,
                                                     int sideHit, ForgeDirection termFace) {
        if (termFace == null) return true;
        return com.gtnhrts.projection.ProjectionMath.isValidAe2TerminalPanelHit(
                eyeX, eyeY, eyeZ, bx, by, bz, hitX, hitY, hitZ,
                sideHit, termFace.offsetX, termFace.offsetY, termFace.offsetZ, termFace.ordinal());
    }

    /**
     * Finds a reachable aim rotation and hit result for a target block within genuine player reach.
     */
    public static AimHit findReachableBlockHit(Minecraft mc, BlockPos3 target) {
        return findReachableBlockHit(mc, target, false);
    }

    public static AimHit findReachableBlockHit(Minecraft mc, BlockPos3 target, boolean stopOnLiquid) {
        EntityPlayerSP player = mc.thePlayer;
        if (player == null || mc.theWorld == null) return null;
        double reach = mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5;
        return findReachableBlockHitFrom(mc.theWorld, getEyePosition(player), target, reach, stopOnLiquid);
    }

    public static AimHit findReachableBlockHitFrom(net.minecraft.world.World world, Vec3 eye, BlockPos3 target, double reach) {
        return findReachableBlockHitFrom(world, eye, target, reach, false);
    }

    public static AimHit findReachableBlockHitFrom(net.minecraft.world.World world, Vec3 eye, BlockPos3 target,
                                                   double reach, boolean stopOnLiquid) {
        if (world == null || eye == null || target == null) return null;

        // Bug #90: For an AE2 TileCableBus hosting a Terminal / Crafting Terminal on a specific face,
        // ONLY aim at & accept hits directly on that Terminal panel face (never click the center Glass Cable!).
        ForgeDirection termFace = null;
        try {
            termFace = com.gtnhrts.compat.UnifiedStorageBridge.findTerminalPartDirection(
                    world.getTileEntity(target.x, target.y, target.z));
        } catch (Throwable ignored) {}
        if (termFace != null) {
            double nx = termFace.offsetX, ny = termFace.offsetY, nz = termFace.offsetZ;
            double eyeDot = (eye.xCoord - (target.x + 0.5)) * nx
                    + (eye.yCoord - (target.y + 0.5)) * ny
                    + (eye.zCoord - (target.z + 0.5)) * nz;
            if (eyeDot <= 0.25) {
                return null;
            }
            // Build aim points right on the thin terminal screen surface (0.06..0.12 inset from face edge)
            double cx = 0.5 + nx * 0.44;
            double cy = 0.5 + ny * 0.44;
            double cz = 0.5 + nz * 0.44;
            double[][] panelOffsets = {
                    {cx, cy, cz},
                    {cx + (nx == 0 ? 0.14 : 0), cy + (ny == 0 ? 0.14 : 0), cz + (nz == 0 ? 0.14 : 0)},
                    {cx - (nx == 0 ? 0.14 : 0), cy - (ny == 0 ? 0.14 : 0), cz - (nz == 0 ? 0.14 : 0)},
                    {0.5 + nx * 0.38, 0.5 + ny * 0.38, 0.5 + nz * 0.38},
                    {0.5 + nx * 0.48, 0.40 + ny * 0.48, 0.5 + nz * 0.48}
            };
            for (double[] off : panelOffsets) {
                double tx = target.x + off[0];
                double ty = target.y + off[1];
                double tz = target.z + off[2];
                double dx = tx - eye.xCoord, dy = ty - eye.yCoord, dz = tz - eye.zCoord;
                if (dx * dx + dy * dy + dz * dz > reach * reach) continue;
                Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, tx, ty, tz);
                MovingObjectPosition hit = rayTraceFromEye(world, eye, rot, reach);
                if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                        && hit.blockX == target.x && hit.blockY == target.y && hit.blockZ == target.z
                        && hit.hitVec != null
                        && isValidAe2TerminalPanelHit(eye.xCoord, eye.yCoord, eye.zCoord,
                                target.x, target.y, target.z,
                                hit.hitVec.xCoord, hit.hitVec.yCoord, hit.hitVec.zCoord,
                                hit.sideHit, termFace)) {
                    return new AimHit(rot, hit);
                }
            }
            return null;
        }

        // First aim directly at the block's exact dynamic bounding-box center (critical for small blocks like Seared Faucets!)
        double cx = 0.5, cy = 0.45, cz = 0.5;
        try {
            net.minecraft.block.Block b = world.getBlock(target.x, target.y, target.z);
            if (b != null) {
                b.setBlockBoundsBasedOnState(world, target.x, target.y, target.z);
                cx = 0.5 * (b.getBlockBoundsMinX() + b.getBlockBoundsMaxX());
                cy = 0.5 * (b.getBlockBoundsMinY() + b.getBlockBoundsMaxY());
                cz = 0.5 * (b.getBlockBoundsMinZ() + b.getBlockBoundsMaxZ());
            }
        } catch (Throwable ignored) {}

        // Candidate aim points: dynamic bbox center, EXPOSED face-surface points (0.02/0.98 inset so standing right
        // under an overhead GT Huge Fluid Pipe at y+1 hits the machine's front face cleanly without clipping the pipe!),
        // then interior/corner fallbacks (chests [0.0625..0.9375, 0..0.875] & partial blocks).
        double[][] offsets = stopOnLiquid ? new double[][]{
                {0.5, 0.85, 0.5},
                {0.5, 0.5, 0.5},
                {0.25, 0.85, 0.5},
                {0.75, 0.85, 0.5},
                {0.5, 0.85, 0.25},
                {0.5, 0.85, 0.75}
        } : new double[][]{
                {cx, cy, cz},
                {0.5, 0.35, 0.02},
                {0.5, 0.65, 0.02},
                {0.5, 0.35, 0.98},
                {0.5, 0.65, 0.98},
                {0.02, 0.35, 0.5},
                {0.02, 0.65, 0.5},
                {0.98, 0.35, 0.5},
                {0.98, 0.65, 0.5},
                {0.5, 0.98, 0.5},
                {0.12, 0.98, 0.5},
                {0.88, 0.98, 0.5},
                {0.5, 0.98, 0.12},
                {0.5, 0.98, 0.88},
                {0.15, 0.98, 0.15},
                {0.85, 0.98, 0.85},
                {0.15, 0.98, 0.85},
                {0.85, 0.98, 0.15},
                {0.5, 0.02, 0.5},
                {0.5, 0.45, 0.5},
                {0.5, 0.85, 0.5},
                {0.5, 0.12, 0.5},
                {0.5, 0.45, 0.12},
                {0.5, 0.45, 0.88},
                {0.12, 0.45, 0.5},
                {0.88, 0.45, 0.5},
                {0.25, 0.7, 0.25},
                {0.75, 0.7, 0.75}
        };

        for (double[] off : offsets) {
            double tx = target.x + off[0];
            double ty = target.y + off[1];
            double tz = target.z + off[2];
            double dx = tx - eye.xCoord;
            double dy = ty - eye.yCoord;
            double dz = tz - eye.zCoord;
            if (dx * dx + dy * dy + dz * dz > reach * reach) {
                continue;
            }
            Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, tx, ty, tz);
            MovingObjectPosition hit = rayTraceFromEye(world, eye, rot, reach, stopOnLiquid);
            if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                    && hit.blockX == target.x && hit.blockY == target.y && hit.blockZ == target.z) {
                return new AimHit(rot, hit);
            }
        }
        return null;
    }

    public static final class AimHit {
        public final Rotation rotation;
        public final MovingObjectPosition hit;

        public AimHit(Rotation rotation, MovingObjectPosition hit) {
            this.rotation = rotation;
            this.hit = hit;
        }
    }

    public void tick(Minecraft mc, boolean keepControl) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            BaritoneHookBridge.setActive(false);
            return;
        }

        if (rightClickCooldown > 0) {
            rightClickCooldown--;
        }

        boolean hasMoveKey = isForced(Input.MOVE_FORWARD) || isForced(Input.MOVE_BACK)
                || isForced(Input.MOVE_LEFT) || isForced(Input.MOVE_RIGHT)
                || isForced(Input.JUMP) || isForced(Input.SNEAK);
        boolean active = keepControl || hasMoveKey || isForced(Input.CLICK_LEFT) || isForced(Input.CLICK_RIGHT);
        BaritoneHookBridge.setActive(active);

        if (active) {
            if (mc.gameSettings != null) {
                BaritoneHookBridge.registerMovementKeyBindings(
                        mc.gameSettings.keyBindJump,
                        mc.gameSettings.keyBindSneak,
                        mc.gameSettings.keyBindForward,
                        mc.gameSettings.keyBindBack,
                        mc.gameSettings.keyBindLeft,
                        mc.gameSettings.keyBindRight,
                        mc.gameSettings.keyBindSprint
                );
                if (!boostKeyResolved) {
                    boostKeyResolved = true;
                    cachedBoostKey = findIc2BoostKeyBinding(mc.gameSettings);
                }
                BaritoneHookBridge.registerBoostKeyBinding(cachedBoostKey);
            }
            if (!(mc.thePlayer.movementInput instanceof BotMovementInput)) {
                mc.thePlayer.movementInput = new BotMovementInput(this);
            }
            boolean sprintForced = isForced(Input.SPRINT);
            // Enable IC2/GraviSuite boostKey ONLY when sprinting (straight runs / horizontal jetpack flight),
            // and NEVER while jumping on 1-block ascents (prevents Quantum Boots 9-block ceiling bonks!)
            boolean boostForced = sprintForced && !isForced(Input.JUMP);
            BaritoneHookBridge.setForcedMovementKeys(
                    isForced(Input.JUMP),
                    isForced(Input.SNEAK),
                    isForced(Input.MOVE_FORWARD),
                    isForced(Input.MOVE_BACK),
                    isForced(Input.MOVE_LEFT),
                    isForced(Input.MOVE_RIGHT),
                    sprintForced,
                    boostForced
            );
            // Engage vanilla sprint immediately on tick 1 instead of waiting for double-tap / edge trigger
            if (sprintForced && isForced(Input.MOVE_FORWARD) && !isForced(Input.SNEAK)
                    && !mc.thePlayer.isSprinting() && !mc.thePlayer.isCollidedHorizontally
                    && mc.thePlayer.getFoodStats().getFoodLevel() > 6) {
                mc.thePlayer.setSprinting(true);
            }
        } else {
            BaritoneHookBridge.clearForcedKeys();
            if (mc.thePlayer.movementInput instanceof BotMovementInput) {
                mc.thePlayer.movementInput = new MovementInputFromOptions(mc.gameSettings);
            }
        }

        // Apply left-click breaking or right-click interaction using player's real aim
        if (isForced(Input.CLICK_LEFT)) {
            setInput(Input.CLICK_RIGHT, false);
            tickBreak(mc);
        } else if (didBreakLastTick) {
            stopBreaking(mc);
        }

        if (isForced(Input.CLICK_RIGHT) && rightClickCooldown <= 0) {
            tickRightClick(mc);
        }
    }

    public boolean rightClickBlockNow(Minecraft mc, AimHit aimHit) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || aimHit == null) return false;
        EntityPlayerSP player = mc.thePlayer;
        float contYaw = com.gtnhrts.baritone.pathing.MobilityMath.unwrapYawRelativeTo(
                player.prevRotationYaw, aimHit.rotation.yaw);
        player.rotationYaw = contYaw;
        player.rotationPitch = aimHit.rotation.pitch;
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                    aimHit.rotation.yaw, aimHit.rotation.pitch, player.onGround));
        }
        ItemStack held = player.getCurrentEquippedItem();
        MovingObjectPosition hit = aimHit.hit;
        boolean ok = mc.playerController.onPlayerRightClick(
                player, mc.theWorld, held,
                hit.blockX, hit.blockY, hit.blockZ,
                hit.sideHit, hit.hitVec);
        if (ok) {
            player.swingItem();
            rightClickCooldown = 4;
            com.gtnhrts.execution.TaskManager.get().notifyStorageRightClicked(
                    new BlockPos3(hit.blockX, hit.blockY, hit.blockZ));
        }
        return ok;
    }

    private void tickBreak(Minecraft mc) {
        Rotation rot = effectiveRotation(mc.thePlayer);
        double reach = mc.playerController.getBlockReachDistance();
        MovingObjectPosition trace = rayTraceFromPlayer(mc, rot, reach);
        if (trace == null || trace.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            stopBreaking(mc);
            return;
        }
        MixinPlayerControllerMP accessor = (MixinPlayerControllerMP) mc.playerController;
        BaritoneHookBridge.setBreakingBlock(true);
        boolean sameBlock = didBreakLastTick
                && trace.blockX == breakingX && trace.blockY == breakingY && trace.blockZ == breakingZ
                && accessor.gtnhrts$isHittingBlock();
        if (!sameBlock) {
            accessor.gtnhrts$syncCurrentPlayItem();
            mc.playerController.clickBlock(trace.blockX, trace.blockY, trace.blockZ, trace.sideHit);
            mc.thePlayer.swingItem();
            breakingX = trace.blockX;
            breakingY = trace.blockY;
            breakingZ = trace.blockZ;
        } else {
            net.minecraft.block.Block beforeBlock = mc.theWorld.getBlock(trace.blockX, trace.blockY, trace.blockZ);
            int beforeMeta = mc.theWorld.getBlockMetadata(trace.blockX, trace.blockY, trace.blockZ);
            mc.playerController.onPlayerDamageBlock(trace.blockX, trace.blockY, trace.blockZ, trace.sideHit);
            mc.thePlayer.swingItem();
            if (beforeBlock != null && !beforeBlock.isAir(mc.theWorld, trace.blockX, trace.blockY, trace.blockZ)
                    && mc.theWorld.isAirBlock(trace.blockX, trace.blockY, trace.blockZ)) {
                try {
                    com.rtsbuilding.rtsbuilding.client.rendering.animation.PlacementAnimationRenderer.addDestroy(
                            new com.rtsbuilding.rtsbuilding.platform.math.BlockPos(trace.blockX, trace.blockY, trace.blockZ),
                            com.rtsbuilding.rtsbuilding.platform.block.BlockState.of(beforeBlock, beforeMeta));
                } catch (Throwable ignored) {}
            }
        }
        didBreakLastTick = true;
    }

    private void stopBreaking(Minecraft mc) {
        BaritoneHookBridge.setBreakingBlock(false);
        if (didBreakLastTick && mc != null && mc.playerController != null) {
            mc.playerController.resetBlockRemoving();
            didBreakLastTick = false;
            breakingX = Integer.MIN_VALUE;
            breakingY = Integer.MIN_VALUE;
            breakingZ = Integer.MIN_VALUE;
        }
    }

    private void tickRightClick(Minecraft mc) {
        Rotation rot = effectiveRotation(mc.thePlayer);
        double reach = mc.playerController.getBlockReachDistance();
        MovingObjectPosition trace = rayTraceFromPlayer(mc, rot, reach);
        if (trace == null || trace.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            return;
        }
        mc.thePlayer.rotationYaw = com.gtnhrts.baritone.pathing.MobilityMath.unwrapYawRelativeTo(
                mc.thePlayer.prevRotationYaw, rot.yaw);
        mc.thePlayer.rotationPitch = rot.pitch;
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                    rot.yaw, rot.pitch, mc.thePlayer.onGround));
        }
        ItemStack held = mc.thePlayer.getCurrentEquippedItem();
        if (mc.playerController.onPlayerRightClick(
                mc.thePlayer, mc.theWorld, held,
                trace.blockX, trace.blockY, trace.blockZ,
                trace.sideHit, trace.hitVec)) {
            mc.thePlayer.swingItem();
            rightClickCooldown = 4;
        }
    }

    public Rotation effectiveRotation(EntityPlayerSP player) {
        if (lookTarget != null) {
            return lookTarget;
        }
        return new Rotation(player.rotationYaw, player.rotationPitch);
    }

    private void onPrePlayerUpdate() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || lookTarget == null) {
            BaritoneHookBridge.setOverrideMoveYaw(null);
            return;
        }
        EntityPlayerSP player = mc.thePlayer;
        if (silentLook && RtsConfig.freeLook) {
            savedRotation = new Rotation(player.rotationYaw, player.rotationPitch);
            player.rotationYaw = com.gtnhrts.baritone.pathing.MobilityMath.unwrapYawRelativeTo(
                    player.prevRotationYaw, lookTarget.yaw);
            player.rotationPitch = lookTarget.pitch;
            BaritoneHookBridge.setOverrideMoveYaw(lookTarget.yaw);
        } else if (smoothWalkMode && !isForced(Input.CLICK_LEFT) && !isForced(Input.CLICK_RIGHT)) {
            savedRotation = null;
            Rotation vis = visualWalkTarget != null ? visualWalkTarget : lookTarget;
            player.rotationYaw = com.gtnhrts.baritone.pathing.MobilityMath.smoothWalkAngleStep(
                    player.prevRotationYaw, vis.yaw, 0.24F, 13.5F, 0.65F);
            float pitchDiff = vis.pitch - player.prevRotationPitch;
            if (Math.abs(pitchDiff) <= 0.45F) {
                player.rotationPitch = player.prevRotationPitch;
            } else {
                float pStep = Math.max(-5.5F, Math.min(5.5F, pitchDiff * 0.20F));
                player.rotationPitch = Math.max(-90.0F, Math.min(90.0F, player.prevRotationPitch + pStep));
            }
            // Exact movement & jump physics always follow exact segment heading!
            BaritoneHookBridge.setOverrideMoveYaw(lookTarget.yaw);
        } else {
            savedRotation = null;
            player.rotationYaw = com.gtnhrts.baritone.pathing.MobilityMath.unwrapYawRelativeTo(
                    player.prevRotationYaw, lookTarget.yaw);
            player.rotationPitch = lookTarget.pitch;
            BaritoneHookBridge.setOverrideMoveYaw(lookTarget.yaw);
        }
    }

    private void onPostPlayerUpdate() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer != null && savedRotation != null) {
            mc.thePlayer.rotationYaw = savedRotation.yaw;
            mc.thePlayer.rotationPitch = savedRotation.pitch;
            savedRotation = null;
        }
    }

    private static Object findIc2BoostKeyBinding(net.minecraft.client.settings.GameSettings gs) {
        if (gs == null || gs.keyBindings == null) return null;
        for (net.minecraft.client.settings.KeyBinding kb : gs.keyBindings) {
            if (kb == null || kb == gs.keyBindSprint) continue;
            String desc = kb.getKeyDescription();
            if (desc != null) {
                String dl = desc.toLowerCase(java.util.Locale.ROOT);
                if (dl.contains("boost")) {
                    return kb;
                }
            }
        }
        return null;
    }

    private static final class BotMovementInput extends MovementInput {
        private final InputOverrideHandler handler;

        BotMovementInput(InputOverrideHandler handler) {
            this.handler = handler;
        }

        @Override
        public void updatePlayerMoveState() {
            this.moveStrafe = 0.0F;
            this.moveForward = 0.0F;
            this.jump = handler.isForced(Input.JUMP);
            this.sneak = handler.isForced(Input.SNEAK);

            if (handler.isForced(Input.MOVE_FORWARD)) this.moveForward += 1.0F;
            if (handler.isForced(Input.MOVE_BACK)) this.moveForward -= 1.0F;
            if (handler.isForced(Input.MOVE_LEFT)) this.moveStrafe += 1.0F;
            if (handler.isForced(Input.MOVE_RIGHT)) this.moveStrafe -= 1.0F;

            if (this.sneak) {
                this.moveStrafe *= 0.3F;
                this.moveForward *= 0.3F;
            }
        }
    }
}
