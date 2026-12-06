package com.gtnhrts.baritone.world;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.baritone.pathing.ActionCosts;
import com.gtnhrts.baritone.pathing.IWorldView;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDoor;
import net.minecraft.block.BlockFalling;
import net.minecraft.block.BlockFence;
import net.minecraft.block.BlockFenceGate;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.BlockSlab;
import net.minecraft.block.BlockStairs;
import net.minecraft.block.BlockWall;
import net.minecraft.block.material.Material;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.init.Blocks;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.util.HashMap;
import java.util.Map;

/**
 * Thread-safe snapshot of loaded 1.7.10 chunks for background A* calculation.
 * Uses Chunk.getBlock / getBlockMetadata directly so EndlessIDs extended block IDs are handled natively.
 */
public final class MinecraftWorldView implements IWorldView {
    private final World world;
    private final EntityPlayerSP player;
    private final Map<Long, Chunk> chunkSnapshot;
    private final boolean allowBreak;
    private final boolean allowPlace;
    private final boolean allowSprint;
    private final int maxFallHeight;
    private final double placePenalty;
    private final GtnhMobilityInspector.MobilityProfile mobility;
    private final java.util.Set<Long> hazardousBlocks;

    private MinecraftWorldView(World world, EntityPlayerSP player, Map<Long, Chunk> snapshot,
                               boolean allowBreak, boolean allowPlace, boolean allowSprint,
                               int maxFallHeight, double placePenalty,
                               GtnhMobilityInspector.MobilityProfile mobility,
                               java.util.Set<Long> hazardousBlocks) {
        this.world = world;
        this.player = player;
        this.chunkSnapshot = snapshot;
        this.allowBreak = allowBreak;
        this.allowPlace = allowPlace;
        this.allowSprint = allowSprint;
        this.maxFallHeight = maxFallHeight;
        this.placePenalty = placePenalty;
        this.mobility = mobility;
        this.hazardousBlocks = hazardousBlocks != null ? hazardousBlocks : java.util.Collections.emptySet();
    }

    /**
     * Must be called on the Minecraft client thread before dispatching A* to a worker thread.
     */
    public static MinecraftWorldView capture(World world, EntityPlayerSP player, int chunkRadius,
                                             boolean allowBreak, boolean allowPlace) {
        Map<Long, Chunk> snapshot = new HashMap<>();
        int pcx = ((int) Math.floor(player.posX)) >> 4;
        int pcz = ((int) Math.floor(player.posZ)) >> 4;
        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                int cx = pcx + dx;
                int cz = pcz + dz;
                if (world.getChunkProvider().chunkExists(cx, cz)) {
                    Chunk c = world.getChunkFromChunkCoords(cx, cz);
                    if (c != null && c.isChunkLoaded) {
                        snapshot.put(ChunkCoordIntPair.chunkXZ2Int(cx, cz), c);
                    }
                }
            }
        }
        boolean canSprint = RtsConfig.allowSprint && player.getFoodStats().getFoodLevel() > 6;
        GtnhMobilityInspector.MobilityProfile mob = GtnhMobilityInspector.inspect(player);
        java.util.Set<Long> hazards = com.gtnhrts.world.GtMachineInspector.collectHazardousTilePositions(world, snapshot.values());
        return new MinecraftWorldView(world, player, snapshot, allowBreak, allowPlace,
                canSprint, mob.maxSafeFallHeight, 20.0, mob, hazards);
    }

    private Chunk getChunk(int blockX, int blockZ) {
        return chunkSnapshot.get(ChunkCoordIntPair.chunkXZ2Int(blockX >> 4, blockZ >> 4));
    }

    public Block getBlock(int x, int y, int z) {
        if (y < 0 || y >= 256) return Blocks.air;
        Chunk c = getChunk(x, z);
        if (c == null) return Blocks.air;
        return c.getBlock(x & 15, y, z & 15);
    }

    public int getMeta(int x, int y, int z) {
        if (y < 0 || y >= 256) return 0;
        Chunk c = getChunk(x, z);
        if (c == null) return 0;
        return c.getBlockMetadata(x & 15, y, z & 15);
    }

    @Override
    public boolean isLoaded(int x, int z) {
        return getChunk(x, z) != null;
    }

    @Override
    public boolean canWalkOn(int x, int y, int z) {
        Block block = getBlock(x, y, z);
        if (block == Blocks.air || block == null) return false;
        if (isDangerous(x, y, z)) return false;
        Material mat = block.getMaterial();
        if (mat == Material.air || mat == Material.water || mat == Material.lava || mat == Material.fire) {
            return false;
        }
        if (block instanceof BlockFence || block instanceof BlockWall || block instanceof BlockFenceGate) {
            return false; // 1.5-block tall collision causes step-up failure
        }
        if (block instanceof BlockSlab || block instanceof BlockStairs) {
            return true;
        }
        if (block == Blocks.ladder || block == Blocks.vine) {
            return true;
        }
        // Reject custom tall TileEntity/altar blocks (e.g., TC4 Infusion Matrix/Pedestal, tall GT machines) whose top exceeds 1.05 blocks
        try {
            if (block.getBlockBoundsMaxY() > 1.05D) {
                return false;
            }
        } catch (Throwable ignored) {}
        return mat.blocksMovement();
    }

    @Override
    public boolean canWalkThrough(int x, int y, int z) {
        Block block = getBlock(x, y, z);
        if (block == Blocks.air || block == null) return true;
        if (isDangerous(x, y, z)) return false;
        if (block == Blocks.ladder || block == Blocks.vine) return true;
        if (block instanceof BlockLiquid || block.getMaterial() == Material.water) {
            return block.getMaterial() == Material.water;
        }
        if (block instanceof BlockDoor) {
            // Hand-openable wooden doors are always passable; iron-material doors (Iron Door, IC2 Reinforced Door)
            // are passable ONLY if currently open or triggered by an adjacent pressure plate!
            if (block == Blocks.iron_door || block.getMaterial() == Material.iron) {
                return isIronDoorPassable(x, y, z);
            }
            return true;
        }
        if (block instanceof BlockFenceGate) {
            return true;
        }
        String unloc = block.getUnlocalizedName();
        if (unloc != null && unloc.toLowerCase().contains("etherealglass")) {
            return true; // Players pass directly through ExtraUtils Ethereal Glass (standard GTNH Cleanroom entrance)
        }
        Material mat = block.getMaterial();
        if (!mat.blocksMovement()) {
            return true;
        }
        if (mat == Material.carpet || block == Blocks.snow_layer) {
            return getMeta(x, y, z) <= 2;
        }
        // Any solid-material TileEntity (TC4 Infusion Altar/Pedestal, GT cables/pipes, AE2 cables, chests, machines)
        // often uses multi-box addCollisionBoxesToList() while returning null from getCollisionBoundingBoxFromPool()!
        try {
            if (block.hasTileEntity(getMeta(x, y, z))) {
                return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
        try {
            AxisAlignedBB bb = block.getCollisionBoundingBoxFromPool(world, x, y, z);
            return bb == null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean isWater(int x, int y, int z) {
        Block b = getBlock(x, y, z);
        return b != null && b.getMaterial() == Material.water;
    }

    @Override
    public boolean isClimbable(int x, int y, int z) {
        Block b = getBlock(x, y, z);
        return b == Blocks.ladder || b == Blocks.vine;
    }

    @Override
    public boolean isDoorOrGate(int x, int y, int z) {
        Block b = getBlock(x, y, z);
        if (b instanceof BlockFenceGate) return true;
        if (b instanceof BlockDoor) {
            if (b == Blocks.iron_door || b.getMaterial() == Material.iron) {
                return isIronDoorPassable(x, y, z);
            }
            return true;
        }
        return false;
    }

    private boolean isIronDoorPassable(int x, int y, int z) {
        int meta = getMeta(x, y, z);
        int baseY = ((meta & 8) != 0) ? (y - 1) : y;
        int lowerMeta = getMeta(x, baseY, z);
        if ((lowerMeta & 4) != 0) {
            return true; // already open
        }
        // Check for an adjacent pressure plate at door foot level (standard Cleanroom Reinforced Door entrance!)
        int[][] adj = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] d : adj) {
            Block nb = getBlock(x + d[0], baseY, z + d[1]);
            if (nb instanceof net.minecraft.block.BlockBasePressurePlate) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean isDangerous(int x, int y, int z) {
        if (!hazardousBlocks.isEmpty()
                && hazardousBlocks.contains(com.gtnhrts.world.GtMachineInspector.packBlockPos(x, y, z))) {
            return true;
        }
        Block b = getBlock(x, y, z);
        if (b == null) return false;
        Material mat = b.getMaterial();
        return mat == Material.lava
                || mat == Material.fire
                || mat == Material.portal
                || b == Blocks.portal
                || b == Blocks.end_portal
                || b == Blocks.cactus
                || b == Blocks.web
                || b == Blocks.fire;
    }

    @Override
    public boolean isFallingBlock(int x, int y, int z) {
        return getBlock(x, y, z) instanceof BlockFalling;
    }

    @Override
    public boolean isFarmland(int x, int y, int z) {
        return getBlock(x, y, z) == Blocks.farmland;
    }

    @Override
    public double getBreakCostTicks(int x, int y, int z) {
        if (!allowBreak) return ActionCosts.COST_INF;
        Block b = getBlock(x, y, z);
        if (b == Blocks.air || b == null) return 0.0;
        if (b == Blocks.bedrock || b == Blocks.chest || b == Blocks.trapped_chest || b == Blocks.ender_chest) {
            return ActionCosts.COST_INF;
        }
        // Never break a block touching liquid or lava
        if (touchesLiquid(x, y, z)) {
            return ActionCosts.COST_INF;
        }
        int meta = getMeta(x, y, z);
        // Avoid breaking TileEntity machines/cables/chests during navigation, EXCEPT GTNH/BartWorks ore TileEntities!
        if (b.hasTileEntity(meta) && !isBreakableOreBlock(b)) {
            return ActionCosts.COST_INF;
        }
        double ticks = ToolSet1710.estimateBreakTicks(player, world, b, meta, x, y, z);
        return ticks >= ActionCosts.COST_INF ? ActionCosts.COST_INF : ticks + 2.0;
    }

    private static boolean isBreakableOreBlock(Block b) {
        if (b == null) return false;
        String cls = b.getClass().getName();
        if (cls.contains("BlockOres") || cls.contains("BWOre") || cls.contains("BlockOre")) {
            return true;
        }
        String unloc = b.getUnlocalizedName();
        if (unloc == null) return false;
        String lower = unloc.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("blockores") || lower.startsWith("tile.ore") || lower.contains(".ore.");
    }

    private boolean touchesLiquid(int x, int y, int z) {
        return isAnyLiquid(x + 1, y, z)
                || isAnyLiquid(x - 1, y, z)
                || isAnyLiquid(x, y + 1, z)
                || isAnyLiquid(x, y, z + 1)
                || isAnyLiquid(x, y, z - 1);
    }

    private boolean isAnyLiquid(int x, int y, int z) {
        Block b = getBlock(x, y, z);
        if (b == null) return false;
        Material m = b.getMaterial();
        return m == Material.water || m == Material.lava;
    }

    @Override
    public boolean canPlaceAt(int x, int y, int z) {
        if (!allowPlace) return false;
        Block b = getBlock(x, y, z);
        if (!(b == Blocks.air || b.getMaterial().isReplaceable())) return false;
        // Bug #12: Never place temporary scaffolding inside an active GhostProjection coordinate!
        try {
            if (com.gtnhrts.projection.ProjectionManager.get().getProjection(
                    new com.gtnhrts.baritone.api.BlockPos3(x, y, z)) != null) {
                return false;
            }
        } catch (Throwable ignored) {}
        return true;
    }

    @Override
    public boolean allowBreak() {
        return allowBreak;
    }

    @Override
    public boolean allowPlace() {
        return allowPlace;
    }

    @Override
    public boolean allowSprint() {
        return allowSprint;
    }

    @Override
    public int maxFallHeight() {
        return maxFallHeight;
    }

    @Override
    public double placeBlockPenalty() {
        return placePenalty;
    }

    @Override
    public boolean isElevatorBlock(int x, int y, int z) {
        return GtnhMobilityInspector.isElevatorBlock(getBlock(x, y, z));
    }

    @Override
    public int findMatchingElevatorY(int x, int elevY, int z, boolean up) {
        return com.gtnhrts.baritone.pathing.MobilityMath.findMatchingElevatorY(
                elevY, up, new com.gtnhrts.baritone.pathing.MobilityMath.ElevatorColumnView() {
                    @Override
                    public boolean isElevator(int y) {
                        return isElevatorBlock(x, y, z);
                    }

                    @Override
                    public int getMeta(int y) {
                        return MinecraftWorldView.this.getMeta(x, y, z);
                    }

                    @Override
                    public boolean isPassableHeadspace(int y) {
                        return canWalkThrough(x, y, z);
                    }

                    @Override
                    public boolean isSolidObstruction(int y) {
                        Block b = getBlock(x, y, z);
                        return b != null && b != Blocks.air && b.getMaterial() != null && b.getMaterial().blocksMovement();
                    }
                });
    }

    @Override
    public boolean canFlyOrJetpack() {
        return mobility != null && mobility.canFlyOrJetpack;
    }

    @Override
    public boolean hasStepAssist() {
        return mobility != null && mobility.hasStepAssist;
    }

    @Override
    public double movementSpeedMultiplier() {
        return mobility != null ? mobility.speedMultiplier : 1.0D;
    }
}
