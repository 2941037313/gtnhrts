package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.Slot;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

/** Client block updates can rebuild a storage tile while its server window still holds the old object. */
public final class OpeningInventory {
    private static final String BARREL = "ganymedes01.etfuturum.tileentities.TileEntityBarrel";
    private static final String WINDOW = "ganymedes01.etfuturum.inventory.ContainerChestGeneric";
    private final TileEntity original;
    private final boolean compartment;
    private final World world;
    private final BlockPos3 pos;
    private final Block block;
    private final int meta, size;
    private TileEntity replacement;

    private OpeningInventory(TileEntity tile, World world, BlockPos3 pos, boolean compartment) {
        this.original = tile;
        this.world = world;
        this.pos = pos;
        this.compartment = compartment;
        block = world.getBlock(pos.x, pos.y, pos.z);
        meta = world.getBlockMetadata(pos.x, pos.y, pos.z);
        size = ((IInventory) tile).getSizeInventory();
    }

    static boolean isBarrel(TileEntity tile) {
        return tile != null && BARREL.equals(tile.getClass().getName());
    }

    /** 木桶开盖与闭合都可能让客户端重建方块实体。只忽略盖子这一位，不放宽普通箱子的身份。 */
    public boolean sameBarrel(TileEntity live) {
        return !compartment && isBarrel(live) && !live.isInvalid() && live.getWorldObj() == world
                && live.xCoord == pos.x && live.yCoord == pos.y && live.zCoord == pos.z
                && world.getBlock(pos.x, pos.y, pos.z) == block
                && (meta & ~8) == (world.getBlockMetadata(pos.x, pos.y, pos.z) & ~8)
                && size > 0 && ((IInventory) live).getSizeInventory() == size;
    }

    public static OpeningInventory barrel(TileEntity tile, BlockPos3 pos) {
        return isBarrel(tile) ? capture(tile, pos) : null;
    }

    static OpeningInventory capture(TileEntity tile, BlockPos3 pos) {
        if (!(tile instanceof IInventory) || tile.getWorldObj() == null) return null;
        boolean compartment = com.gtnhrts.world.StationRegistry.isBinnieCompartmentTile(tile);
        if (!compartment && !isBarrel(tile)) return null;
        return new OpeningInventory(tile, tile.getWorldObj(), pos, compartment);
    }

    static boolean lidOpened(int before, int after, int size, int currentSize) {
        return (before & 8) == 0 && after == (before | 8) && size > 0 && size == currentSize;
    }

    boolean matches(TileEntity live) {
        if (live == null || live.isInvalid() || live.getClass() != original.getClass() || live.getWorldObj() != world
                || live.xCoord != pos.x || live.yCoord != pos.y || live.zCoord != pos.z
                || world.getBlock(pos.x, pos.y, pos.z) != block) return false;
        if (live == original) return replacement == null;
        int current = world.getBlockMetadata(pos.x, pos.y, pos.z);
        int capacity = ((IInventory) live).getSizeInventory();
        if (compartment) {
            if (current != meta || size <= 0 || capacity != size
                    || !com.gtnhrts.world.StationRegistry.isBinnieCompartmentTile(live)) return false;
        } else if (!lidOpened(meta, current, size, capacity)) return false;
        if (replacement == null) replacement = live;
        return live == replacement;
    }

    boolean matchesWindow(Container window) {
        if (window == null || !world.blockExists(pos.x, pos.y, pos.z)) return false;
        var current = world.getTileEntity(pos.x, pos.y, pos.z);
        if (!matches(current)) return false;
        if (compartment) return CompartmentProxyHelper.matchesBinnieTargetTile(window, current);
        if (!WINDOW.equals(window.getClass().getName())) return false;
        int slots = 0;
        for (Object entry : window.inventorySlots) {
            if (entry instanceof Slot slot && slot.inventory instanceof TileEntity owner) {
                if (owner != original && owner != replacement) return false;
                slots++;
            }
        }
        return slots == size;
    }
}
