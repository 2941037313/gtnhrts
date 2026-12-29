package com.rtsforeman.world;

import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.world.World;

/**
 * 双箱子（大箱子）坐标规范化：两半只保留一个账本条目（规范半格 = 坐标字典序较小的一半）。
 * 从 gtnhrts {@code StationRegistry.DoubleChestPolicy}（L2219–2245）与
 * {@code StationRegistry.findPairedDoubleChestPos}（L2247–2257）原样搬来（纯原版世界查询，无 gtnhrts 依赖）。
 */
public final class DoubleChests {

    private static final int[][] SIDES = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };

    private DoubleChests() {}

    /** 规范半格：x 小者优先；x 相同看 z；再相同看 y。 */
    public static boolean isCanonicalHalf(BlockPos3 self, BlockPos3 pairedNeighbor) {
        if (self == null || pairedNeighbor == null) return true;
        if (self.x != pairedNeighbor.x) {
            return self.x < pairedNeighbor.x;
        }
        if (self.z != pairedNeighbor.z) {
            return self.z < pairedNeighbor.z;
        }
        return self.y <= pairedNeighbor.y;
    }

    public static BlockPos3 findPairedDoubleChestPos(World world, BlockPos3 pos) {
        if (world == null || pos == null) return null;
        TileEntity selfTe = world.getTileEntity(pos.x, pos.y, pos.z);
        if (!(selfTe instanceof TileEntityChest)) return null;
        Object chestBlock = world.getBlock(pos.x, pos.y, pos.z);
        if (chestBlock == null) return null;
        for (int[] side : SIDES) {
            BlockPos3 nb = pos.offset(side[0], 0, side[1]);
            if (!world.blockExists(nb.x, nb.y, nb.z)) continue;
            TileEntity other = world.getTileEntity(nb.x, nb.y, nb.z);
            if (other == null || other.isInvalid() || other.getClass() != selfTe.getClass()) continue;
            if (world.getBlock(nb.x, nb.y, nb.z) == chestBlock) return nb;
        }
        return null;
    }

    /** 把双箱任一半解析为规范半格；其它方块原样返回（等价原 ForemanStations.canonicalBindingPos）。 */
    public static BlockPos3 canonical(World world, BlockPos3 pos) {
        if (world == null || pos == null) return pos;
        try {
            TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
            if (te instanceof TileEntityChest) {
                BlockPos3 partner = findPairedDoubleChestPos(world, pos);
                if (partner != null && !isCanonicalHalf(pos, partner)) {
                    return partner;
                }
            }
        } catch (Throwable ignored) {}
        return pos;
    }
}
