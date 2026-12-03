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
    private Rotation savedRotation;
    private boolean silentLook;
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
        this.silentLook = silent;
    }

    public void clearLookTarget() {
        this.lookTarget = null;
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
     */
    public static BlockPos3 getPlayerFeet(EntityPlayerSP player) {
        double feetY = player.boundingBox != null ? player.boundingBox.minY : (player.posY - player.yOffset);
        return new BlockPos3(
                (int) Math.floor(player.posX),
                (int) Math.floor(feetY + 0.05),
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

    /**
     * Finds the nearest walkable standing block within vanilla reach of {@code target} whose eye position
     * has an unobstructed raytrace line-of-sight to {@code target}. Solves piped/cabled GT factories where
     * cardinal adjacent tiles have overhead pipes at head height while diagonal/stepped tiles can reach cleanly!
     */
    public static BlockPos3 findBestLineOfSightStandPos(Minecraft mc, BlockPos3 target) {
        return findBestLineOfSightStandPos(mc, target, false);
    }

    public static BlockPos3 findBestLineOfSightStandPos(Minecraft mc, BlockPos3 target, boolean excludeCurrentFeet) {
        java.util.List<BlockPos3> cands = findLineOfSightStandCandidates(mc, target, excludeCurrentFeet);
        return cands.isEmpty() ? null : cands.get(0);
    }

    /**
     * Bug #89: Returns up to 8 ranked walkable line-of-sight vantage tiles around {@code target},
     * strongly preferring same-floor / ground-level tiles with at least one walkable neighbor exit
     * over elevated machine/boiler tops (preventing Baritone "No valid path found to GoalBlock(top-of-boiler)").
     */
    public static java.util.List<BlockPos3> findLineOfSightStandCandidates(Minecraft mc, BlockPos3 target, boolean excludeCurrentFeet) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || target == null) {
            return java.util.Collections.emptyList();
        }
        net.minecraft.world.World world = mc.theWorld;
        double reach = Math.max(3.4, (mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5) - 0.35);
        BlockPos3 playerFeet = getPlayerFeet(mc.thePlayer);
        ForgeDirection termFace = null;
        try {
            termFace = com.gtnhrts.compat.UnifiedStorageBridge.findTerminalPartDirection(
                    world.getTileEntity(target.x, target.y, target.z));
        } catch (Throwable ignored) {}

        java.util.List<Object[]> scored = new java.util.ArrayList<>();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = -5; dy <= 2; dy++) {
                    int sx = target.x + dx;
                    int sy = target.y + dy;
                    int sz = target.z + dz;
                    if (sy < 1 || sy > 253) continue;
                    if (excludeCurrentFeet && sx == playerFeet.x && sy == playerFeet.y && sz == playerFeet.z) continue;
                    if (sx == target.x && sz == target.z && (sy == target.y || sy + 1 == target.y)) continue;
                    if (!isStandableTile(world, sx, sy, sz)) continue;
                    Vec3 eye = Vec3.createVectorHelper(sx + 0.5, sy + 1.62, sz + 0.5);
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
                    // CRITICAL: Never prefer standing directly ON TOP of the target block (sy == target.y + 1),
                    // otherwise mining it drops the player into a 2-deep 1x1 pit!
                    boolean standingOnTarget = (sx == target.x && sz == target.z && sy == target.y + 1);
                    double elevPenalty = (standingOnTarget ? 120.0 : 0.0)
                            + ((sy > target.y && sy != playerFeet.y) ? 10.0 : 0.0)
                            + Math.abs(sy - playerFeet.y) * 5.0
                            + (exits == 0 ? 40.0 : (exits == 1 ? 3.0 : 0.0));
                    double faceBonus = 0.0;
                    if (termFace != null) {
                        // Strongly prefer standing directly in front of an AE2 Terminal face!
                        int fx = target.x + termFace.offsetX;
                        int fz = target.z + termFace.offsetZ;
                        if (sx == fx && sz == fz && sy == target.y) faceBonus = -12.0;
                        else if (dx * termFace.offsetX + dz * termFace.offsetZ > 0) faceBonus = -4.0;
                    }
                    double score = (dx * dx + dy * dy + dz * dz) * 1.5
                            + new BlockPos3(sx, sy, sz).distSq(playerFeet) * 0.12
                            + elevPenalty + faceBonus;
                    scored.add(new Object[]{score, new BlockPos3(sx, sy, sz)});
                }
            }
        }
        scored.sort(java.util.Comparator.comparingDouble(a -> (Double) a[0]));
        int limit = Math.min(8, scored.size());
        java.util.List<BlockPos3> out = new java.util.ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            out.add((BlockPos3) scored.get(i)[1]);
        }
        return out;
    }

    private static boolean isStandableTile(net.minecraft.world.World world, int x, int y, int z) {
        if (y < 1 || y > 253) return false;
        net.minecraft.block.Block floor = world.getBlock(x, y - 1, z);
        net.minecraft.block.Block feetB = world.getBlock(x, y, z);
        net.minecraft.block.Block headB = world.getBlock(x, y + 1, z);
        if (floor == null || !floor.getMaterial().blocksMovement()) return false;
        if (feetB != null && feetB.getMaterial().blocksMovement()) return false;
        if (headB != null && headB.getMaterial().blocksMovement()) return false;
        return true;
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
        player.rotationYaw = aimHit.rotation.yaw;
        player.rotationPitch = aimHit.rotation.pitch;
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
        if (silentLook && RtsConfig.freeLook) {
            savedRotation = new Rotation(mc.thePlayer.rotationYaw, mc.thePlayer.rotationPitch);
            mc.thePlayer.rotationYaw = lookTarget.yaw;
            mc.thePlayer.rotationPitch = lookTarget.pitch;
            BaritoneHookBridge.setOverrideMoveYaw(lookTarget.yaw);
        } else {
            savedRotation = null;
            mc.thePlayer.rotationYaw = lookTarget.yaw;
            mc.thePlayer.rotationPitch = lookTarget.pitch;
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
