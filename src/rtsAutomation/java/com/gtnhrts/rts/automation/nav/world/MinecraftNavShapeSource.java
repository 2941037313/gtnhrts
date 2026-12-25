package com.gtnhrts.rts.automation.nav.world;

import com.gtnhrts.rts.autocore.nav.NavAabb;
import com.gtnhrts.rts.autocore.nav.NavBlock;
import com.gtnhrts.rts.autocore.nav.NavShapeSource;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDoor;
import net.minecraft.block.BlockLadder;
import net.minecraft.block.BlockVine;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.world.World;

/**
 * The only P039 class reading real block collision boxes. Main-thread, read-only, never loads a
 * chunk or mutates a block. Any unavailable or failed read becomes loaded=false, never air.
 */
public final class MinecraftNavShapeSource implements NavShapeSource {
    private final World fixedWorld;

    /** Uses the current client world on each call; never caches a World across calls. */
    public MinecraftNavShapeSource() {
        this.fixedWorld = null;
    }

    /** Explicit already-loaded world for caller-owned main-thread reads. */
    public MinecraftNavShapeSource(World world) {
        if (world == null) throw new IllegalArgumentException("world");
        this.fixedWorld = world;
    }

    @Override
    public NavBlock shapeOf(BlockView view, long tick) {
        if (view == null) throw new IllegalArgumentException("view");
        BlockPos pure = view.pos();
        if (!view.loaded()) return unknown(pure, view.blockId());
        World world = fixedWorld != null ? fixedWorld : currentWorld();
        if (world == null) return unknown(pure, view.blockId());
        int x = pure.x();
        int y = pure.y();
        int z = pure.z();
        try {
            if (world.getChunkProvider() == null
                    || !world.getChunkProvider().chunkExists(x >> 4, z >> 4)) {
                return unknown(pure, view.blockId());
            }
            Block block = world.getBlock(x, y, z);
            if (block == null) return unknown(pure, view.blockId());
            Material material = block.getMaterial();
            boolean door = block instanceof BlockDoor;
            boolean water = material == Material.water;
            boolean lava = material == Material.lava;
            boolean ladder = block instanceof BlockLadder || block instanceof BlockVine;
            boolean closedWoodDoor = false;
            if (door && material == Material.wood) {
                // Vanilla 1.7.10 metadata bit 3 means upper half; the authoritative open bit 2
                // lives on the lower half for both door blocks (BlockDoor.func_150012_g).
                int meta = world.getBlockMetadata(x, y, z);
                if ((meta & 8) != 0) meta = world.getBlockMetadata(x, y - 1, z);
                closedWoodDoor = (meta & 4) == 0;
            }
            List<NavAabb> collisions = new ArrayList<>();
            if (!water && !lava) {
                for (AxisAlignedBB box : realBoxes(world, block, x, y, z)) {
                    NavAabb converted = convert(box, x, y, z);
                    if (converted == null) return unknown(pure, view.blockId());
                    collisions.add(converted);
                }
            }
            return new NavBlock(pure, true, collisions, door, closedWoodDoor, ladder, water, lava,
                    view.blocksSight(), view.blockId());
        } catch (Throwable unavailable) {
            // No exception text or block coordinates enter diagnostics; unknown remains explicit.
            return unknown(pure, view.blockId());
        }
    }

    /** Live snapshots are accepted only for the currently loaded world/dimension. */
    public boolean dimensionMatches(int snapshotDimension) {
        World world = fixedWorld != null ? fixedWorld : currentWorld();
        try {
            return world != null && world.provider != null && world.provider.dimensionId == snapshotDimension;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<AxisAlignedBB> realBoxes(World world, Block block, int x, int y, int z) {
        List<AxisAlignedBB> out = new ArrayList<>();
        AxisAlignedBB mask = AxisAlignedBB.getBoundingBox(x, y, z, x + 1, y + 1, z + 1);
        RuntimeException failure = null;
        try {
            block.addCollisionBoxesToList(world, x, y, z, mask, (List<AxisAlignedBB>) (List<?>) out, null);
        } catch (RuntimeException thrown) {
            failure = thrown;
            out.clear();
        }
        if (out.isEmpty() || failure != null) {
            AxisAlignedBB selected = null;
            try {
                selected = block.getCollisionBoundingBoxFromPool(world, x, y, z);
            } catch (RuntimeException ignored) {
            }
            if (selected != null) out.add(selected);
        }
        if (out.isEmpty() && failure != null) throw failure;
        return out;
    }

    private static NavAabb convert(AxisAlignedBB box, int x, int y, int z) {
        if (box == null) return null;
        try {
            return new NavAabb(box.minX - x, box.minY - y, box.minZ - z,
                    box.maxX - x, box.maxY - y, box.maxZ - z);
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static World currentWorld() {
        Minecraft minecraft = Minecraft.getMinecraft();
        return minecraft == null ? null : minecraft.theWorld;
    }

    private static NavBlock unknown(BlockPos pos, String blockId) {
        return new NavBlock(pos, false, List.of(), false, false, false, false, false, false,
                blockId == null ? "unknown:block" : blockId);
    }
}
