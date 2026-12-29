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
    private final Class<?> type;
    private final boolean compartment;
    private final World world;
    private final BlockPos3 pos;
    private final Block block;
    private final int meta, size;

    private OpeningInventory(TileEntity tile, World world, BlockPos3 pos, boolean compartment) {
        type = tile.getClass();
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

    public static OpeningInventory capture(TileEntity tile, BlockPos3 pos) {
        if (!(tile instanceof IInventory) || tile.getWorldObj() == null) return null;
        boolean compartment = com.gtnhrts.world.StationRegistry.isBinnieCompartmentTile(tile);
        if (!compartment && !isBarrel(tile)) return null;
        return new OpeningInventory(tile, tile.getWorldObj(), pos, compartment);
    }

    /** 开盖、闭盖和重复的方块更新均可重建木桶，只忽略盖子这一位。 */
    static boolean sameBarrelState(int before, int after) {
        return (before & ~8) == (after & ~8);
    }

    public boolean matches(TileEntity live) {
        if (!sameLocation(live) || live.isInvalid() || world.getBlock(pos.x, pos.y, pos.z) != block) return false;
        int current = world.getBlockMetadata(pos.x, pos.y, pos.z);
        return compartment ? current == meta && com.gtnhrts.world.StationRegistry.isBinnieCompartmentTile(live)
                : sameBarrelState(meta, current);
    }

    // A window may keep any earlier instance, including one already marked invalid by the client.
    private boolean sameLocation(TileEntity tile) {
        return tile != null && tile.getClass() == type && tile.getWorldObj() == world
                && tile.xCoord == pos.x && tile.yCoord == pos.y && tile.zCoord == pos.z
                && size > 0 && ((IInventory) tile).getSizeInventory() == size;
    }

    public static boolean validBarrelWindow(Container window, TileEntity tile, BlockPos3 pos) {
        if (!isBarrel(tile)) return true;
        var barrel = capture(tile, pos);
        return barrel != null && barrel.matchesWindow(window);
    }

    TileEntity liveTile() {
        return world.blockExists(pos.x, pos.y, pos.z) ? world.getTileEntity(pos.x, pos.y, pos.z) : null;
    }

    boolean matchesWindow(Container window) {
        return matchesWindow(window, liveTile());
    }

    boolean matchesWindow(Container window, TileEntity current) {
        if (window == null || !matches(current)) return false;
        if (compartment) return CompartmentProxyHelper.matchesBinnieTargetTile(window, current);
        if (!WINDOW.equals(window.getClass().getName())) return false;
        int slots = 0;
        for (Object entry : window.inventorySlots) {
            if (entry instanceof Slot slot && slot.inventory instanceof TileEntity owner) {
                if (!sameLocation(owner)) return false;
                slots++;
            }
        }
        return slots == size;
    }
}
