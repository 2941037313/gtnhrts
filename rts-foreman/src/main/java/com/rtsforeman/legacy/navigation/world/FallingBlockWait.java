package com.rtsforeman.legacy.navigation.world;

import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.block.BlockFalling;
import net.minecraft.entity.item.EntityFallingBlock;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.world.World;

/** 客户端刚挖空的格子可能在方块更新和下落实体同步之间短暂显示为空气。 */
public final class FallingBlockWait {
    private BlockPos3 watched;
    private int quietTicks;

    public void reset() {
        watched = null;
        quietTicks = 0;
    }

    public void beforeBreak(World world, BlockPos3 pos) {
        if (world.getBlock(pos.x, pos.y, pos.z) instanceof BlockFalling
                || world.getBlock(pos.x, pos.y + 1, pos.z) instanceof BlockFalling) {
            watched = pos;
            quietTicks = 0;
        }
    }

    public boolean waiting(World world, BlockPos3 pos) {
        if (!world.isAirBlock(pos.x, pos.y, pos.z)) return false;
        if (!pos.equals(watched)) {
            if (!(world.getBlock(pos.x, pos.y + 1, pos.z) instanceof BlockFalling)) return false;
            watched = pos;
            quietTicks = 0;
        }
        // 只看同一列，到第一块挡住下落的实体方块为止。
        int top = pos.y + 1;
        while (top < 256 && world.isAirBlock(pos.x, top, pos.z)) top++;
        AxisAlignedBB column = AxisAlignedBB.getBoundingBox(pos.x + 0.1, pos.y, pos.z + 0.1,
                pos.x + 0.9, top, pos.z + 0.9);
        boolean falling = (top < 256 && world.getBlock(pos.x, top, pos.z) instanceof BlockFalling)
                || !world.getEntitiesWithinAABB(EntityFallingBlock.class, column).isEmpty();
        if (falling) quietTicks = 0;
        if (falling || ++quietTicks < 5) return true;
        reset();
        return false;
    }
}
