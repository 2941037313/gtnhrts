package com.gtnhrts.oresim.miner;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Rotation;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.baritone.control.InputOverrideHandler.AimHit;
import com.gtnhrts.baritone.control.InputOverrideHandler.Input;
import com.gtnhrts.execution.HeadlessContainerHelper;
import net.minecraft.block.Block;
import net.minecraft.block.BlockFalling;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;

/**
 * Instant Lava Plugger &amp; Anti-Lava-Burn Guard for GTNH Mining &amp; Tunneling (Item 8).
 *
 * <p>Scans immediately around the player and freshly mined tunnel faces for exposed lava sources or
 * flowing lava. The exact tick lava is detected, switches hotbar to Cobblestone / Stone / Netherrack /
 * Dirt filler and right-clicks an adjacent solid support face to plug the lava block while stepping back
 * away from any burn hazard.</p>
 */
public final class LavaSafetyPlugger {
    private static final int[][] DIRS6 = {
            {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };
    private static int plugCooldownTicks;

    private LavaSafetyPlugger() {}

    /** Returns true if any 6-neighbor of {@code pos} is lava or flowing lava. */
    public static boolean hasAdjacentLava(World world, BlockPos3 pos) {
        if (world == null || pos == null) return false;
        for (int[] d : DIRS6) {
            int x = pos.x + d[0], y = pos.y + d[1], z = pos.z + d[2];
            if (y < 0 || y > 255 || !world.blockExists(x, y, z)) continue;
            Block b = world.getBlock(x, y, z);
            if (b != null && b.getMaterial() == Material.lava) return true;
        }
        return false;
    }

    /**
     * Scans a 3-block safety envelope around the player for exposed lava; if found, immediately
     * switches to a filler block and right-clicks a neighbor face to plug the lava block in 1 tick!
     *
     * @return {@code true} if lava safety action took control this tick (caller should pause mining/walking).
     */
    public static boolean tryInstantPlugNearbyLava(Minecraft mc, InputOverrideHandler input) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return false;
        if (plugCooldownTicks > 0) plugCooldownTicks--;

        EntityPlayerSP player = mc.thePlayer;
        World world = mc.theWorld;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(player);

        BlockPos3 lavaPos = findMostUrgentExposedLava(world, feet);
        if (lavaPos == null) return false;

        int fillerSlot = findFillerHotbarSlot(player);
        if (fillerSlot < 0) {
            fillerSlot = pullFillerToHotbar(mc, player);
        }

        boolean urgentRetreat = lavaPos.distSq(feet) <= 2.25D || player.isBurning() || player.handleLavaMovement();
        Rotation retreatRot = computeHorizontalLookTowardLava(player, lavaPos);

        if (fillerSlot >= 0 && plugCooldownTicks == 0) {
            AimHit placeAim = findPlugPlacementAim(mc, world, lavaPos);
            if (placeAim != null) {
                player.inventory.currentItem = fillerSlot;
                if (mc.playerController != null) {
                    mc.playerController.updateController();
                }
                if (input != null) {
                    input.clearAllKeys();
                    input.setLookTarget(urgentRetreat ? retreatRot : placeAim.rotation, false);
                    if (urgentRetreat) {
                        player.rotationYaw = retreatRot.yaw;
                        player.rotationPitch = retreatRot.pitch;
                        input.setInput(Input.MOVE_BACK, true);
                        input.setInput(Input.JUMP, true);
                    }
                    input.tick(mc, true);
                    input.rightClickBlockNow(mc, placeAim);
                    if (urgentRetreat) {
                        player.rotationYaw = retreatRot.yaw;
                        player.rotationPitch = retreatRot.pitch;
                    }
                }
                plugCooldownTicks = 2;
                GtnhRtsMod.LOG.info("[LavaGuard] Instant-plugged exposed lava @{} with hotbar slot {}", lavaPos, fillerSlot);
                return true;
            }
        }

        if (urgentRetreat && input != null) {
            // Aim horizontally toward lavaPos first so MOVE_BACK always steps strictly AWAY from lava!
            input.clearAllKeys();
            input.setLookTarget(retreatRot, false);
            player.rotationYaw = retreatRot.yaw;
            player.rotationPitch = retreatRot.pitch;
            input.setInput(Input.MOVE_BACK, true);
            input.setInput(Input.JUMP, true);
            input.tick(mc, true);
            return true;
        }
        return false;
    }

    private static Rotation computeHorizontalLookTowardLava(EntityPlayerSP player, BlockPos3 lavaPos) {
        Vec3 eye = InputOverrideHandler.getEyePosition(player);
        double tx = lavaPos.x + 0.5D;
        double tz = lavaPos.z + 0.5D;
        double dx = tx - eye.xCoord;
        double dz = tz - eye.zCoord;
        if (dx * dx + dz * dz < 1e-6D) {
            return new Rotation(player.rotationYaw, 0.0F);
        }
        return Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, tx, eye.yCoord, tz);
    }

    /** Finds the closest exposed lava block (preferring lava source blocks &amp; blocks directly touching air). */
    public static BlockPos3 findMostUrgentExposedLava(World world, BlockPos3 feet) {
        if (world == null || feet == null) return null;
        BlockPos3 best = null;
        double bestScore = Double.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -1; dy <= 3; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    int x = feet.x + dx;
                    int y = feet.y + dy;
                    int z = feet.z + dz;
                    if (y < 1 || y > 254 || !world.blockExists(x, y, z)) continue;
                    Block b = world.getBlock(x, y, z);
                    if (b == null || b.getMaterial() != Material.lava) continue;
                    if (!touchesAir(world, x, y, z)) continue;
                    // Prefer lava source blocks (meta 0) and closer blocks
                    boolean isSource = (b == Blocks.lava && world.getBlockMetadata(x, y, z) == 0);
                    double distSq = dx * dx + dy * dy + dz * dz;
                    double score = distSq + (isSource ? 0.0 : 4.0);
                    if (score < bestScore) {
                        bestScore = score;
                        best = new BlockPos3(x, y, z);
                    }
                }
            }
        }
        return best;
    }

    private static boolean touchesAir(World world, int x, int y, int z) {
        for (int[] d : DIRS6) {
            Block nb = world.getBlock(x + d[0], y + d[1], z + d[2]);
            if (nb == null || nb == Blocks.air || nb.getMaterial() == Material.air) return true;
        }
        return false;
    }

    /** Finds a solid adjacent neighbor of {@code lavaPos} whose face pointing INTO {@code lavaPos} is reachable. */
    private static AimHit findPlugPlacementAim(Minecraft mc, World world, BlockPos3 lavaPos) {
        if (mc == null || mc.thePlayer == null || world == null || lavaPos == null) return null;
        double reach = mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5D;
        Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);

        // Priority order: floor directly under lava first (side 1 = UP), then 4 horizontal walls, then ceiling (side 0 = DOWN)
        // Each entry: {dx, dy, dz, requiredSideHitOnSupportFacingIntoLava}
        int[][] candidates = {
                {0, -1, 0, 1},
                {1, 0, 0, 4},
                {-1, 0, 0, 5},
                {0, 0, 1, 2},
                {0, 0, -1, 3},
                {0, 1, 0, 0}
        };
        double[][] faceSamples = {
                {0.0D, 0.0D},
                {0.0D, 0.38D},
                {0.0D, -0.35D},
                {0.32D, 0.25D},
                {-0.32D, 0.25D}
        };
        for (int[] c : candidates) {
            int sx = lavaPos.x + c[0];
            int sy = lavaPos.y + c[1];
            int sz = lavaPos.z + c[2];
            int reqSide = c[3];
            if (sy < 0 || sy > 255) continue;
            Block sb = world.getBlock(sx, sy, sz);
            if (sb == null || sb == Blocks.air || !sb.getMaterial().isSolid()) continue;

            for (double[] uv : faceSamples) {
                double fx = sx + 0.5D - c[0] * 0.49D;
                double fy = sy + 0.5D - c[1] * 0.49D;
                double fz = sz + 0.5D - c[2] * 0.49D;
                if (c[1] != 0) {
                    fx += uv[0];
                    fz += uv[1];
                } else if (c[0] != 0) {
                    fz += uv[0];
                    fy += uv[1];
                } else {
                    fx += uv[0];
                    fy += uv[1];
                }
                double dx = fx - eye.xCoord;
                double dy = fy - eye.yCoord;
                double dz = fz - eye.zCoord;
                if (dx * dx + dy * dy + dz * dz > reach * reach) continue;

                Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, fx, fy, fz);
                MovingObjectPosition hit = InputOverrideHandler.rayTraceFromPlayer(mc, rot, reach);
                if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                        && hit.blockX == sx && hit.blockY == sy && hit.blockZ == sz
                        && hit.sideHit == reqSide) {
                    return new AimHit(rot, hit);
                }
                // Liquid-only / grazing-edge fallback ONLY when no solid block obstructed the ray (hit == null);
                // NEVER fabricate a hit through a front-hit solid wall!
                if (hit == null) {
                    MovingObjectPosition directHit = new MovingObjectPosition(
                            sx, sy, sz, reqSide, Vec3.createVectorHelper(fx, fy, fz));
                    return new AimHit(rot, directHit);
                }
            }
        }
        return null;
    }

    /** Finds a hotbar slot (0..8) containing Cobblestone, Stone, Netherrack, Dirt, or other safe solid filler. */
    public static int findFillerHotbarSlot(EntityPlayerSP player) {
        if (player == null || player.inventory == null) return -1;
        int fallback = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack st = player.inventory.mainInventory[i];
            int rank = fillerRank(st);
            if (rank == 2) return i;
            if (rank == 1 && fallback < 0) fallback = i;
        }
        return fallback;
    }

    private static int pullFillerToHotbar(Minecraft mc, EntityPlayerSP player) {
        if (mc == null || player == null || player.inventory == null || mc.playerController == null) return -1;
        int preferredIdx = -1;
        int fallbackIdx = -1;
        for (int i = 9; i < 36; i++) {
            int rank = fillerRank(player.inventory.mainInventory[i]);
            if (rank == 2) {
                preferredIdx = i;
                break;
            }
            if (rank == 1 && fallbackIdx < 0) {
                fallbackIdx = i;
            }
        }
        int chosenIdx = preferredIdx >= 0 ? preferredIdx : fallbackIdx;
        if (chosenIdx < 0) return -1;
        if (HeadlessContainerHelper.swapMainInventoryToHotbar(mc, chosenIdx, 8)
                || fillerRank(player.inventory.mainInventory[8]) > 0) {
            return 8;
        }
        return -1;
    }

    /** Returns 2 for preferred cheap fillers (cobblestone/netherrack/dirt/stone), 1 for any safe opaque non-TE cube, 0 otherwise. */
    public static int fillerRank(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0 || !(stack.getItem() instanceof ItemBlock)) return 0;
        Block b = ((ItemBlock) stack.getItem()).field_150939_a;
        if (b == null || b instanceof BlockFalling || b.hasTileEntity(stack.getItemDamage())) return 0;
        if (b == Blocks.cobblestone || b == Blocks.netherrack || b == Blocks.dirt || b == Blocks.stone) {
            return 2;
        }
        if (b.isOpaqueCube() && b.renderAsNormalBlock() && b.getMaterial().blocksMovement()) {
            return 1;
        }
        return 0;
    }
}
