package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.production.execution.GtnhToolMatcher;
import com.rtsforeman.legacy.production.lines.ProductionLineStore;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.PassiveBlacklistStore;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.world.World;

/**
 * {@link BuildWorldView} 的 Minecraft 1.7.10 客户端实现（只读；服务器拒绝的操作会在真正放置/拆除时再次校验）。
 */
public final class MinecraftBuildWorldView implements BuildWorldView {
    private final World world;

    public MinecraftBuildWorldView(World world) {
        this.world = world;
    }

    private Block block(int x, int y, int z) {
        if (world == null || y < 0 || y > 255) return null;
        if (!world.blockExists(x, y, z)) return null;
        return world.getBlock(x, y, z);
    }

    @Override
    public boolean isLoaded(int x, int y, int z) {
        if (world == null || y < 0 || y > 255) return false;
        try {
            return world.blockExists(x, y, z);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean isAir(int x, int y, int z) {
        Block b = block(x, y, z);
        return b == null || b.isAir(world, x, y, z);
    }

    @Override
    public boolean isLiquid(int x, int y, int z) {
        Block b = block(x, y, z);
        if (b == null || b.isAir(world, x, y, z)) return false;
        Material m = b.getMaterial();
        return m != null && m.isLiquid();
    }

    @Override
    public boolean isReplaceable(int x, int y, int z) {
        Block b = block(x, y, z);
        if (b == null || b.isAir(world, x, y, z)) return true;
        Material m = b.getMaterial();
        if (m != null && m.isLiquid()) return false;
        return b.isReplaceable(world, x, y, z);
    }

    @Override
    public boolean isClearableCover(int x, int y, int z) {
        Block b = block(x, y, z);
        if (b == null || b.isAir(world, x, y, z)) return false;
        Material m = b.getMaterial();
        if (m == null || m.isLiquid()) return false;
        if (b.isReplaceable(world, x, y, z)) return true;
        if (m == Material.plants || m == Material.vine || m == Material.leaves) return true;
        return b == net.minecraft.init.Blocks.snow_layer;
    }

    @Override
    public boolean isSolidSupport(int x, int y, int z) {
        Block b = block(x, y, z);
        if (b == null || b.isAir(world, x, y, z)) return false;
        Material m = b.getMaterial();
        if (m == null || m.isLiquid() || !m.blocksMovement()) return false;
        return !b.isReplaceable(world, x, y, z);
    }

    @Override
    public boolean isUnbreakable(int x, int y, int z) {
        if (world == null || y < 1 || y > 255) return true;
        if (!world.blockExists(x, y, z)) return true;
        Block b = world.getBlock(x, y, z);
        if (b == null || b.isAir(world, x, y, z)) return false;
        if (b == net.minecraft.init.Blocks.bedrock) return true;
        try {
            GtnhToolMatcher.BlockRequirement req =
                    GtnhToolMatcher.inspectBlockRequirement(world, new BlockPos3(x, y, z));
            return req != null && req.unbreakable;
        } catch (Throwable ignored) {
            // 分类失败时按「不可破坏」处理，宁可跳过一列也不误拆。
            return true;
        }
    }

    @Override
    public boolean hasTileEntity(int x, int y, int z) {
        if (world == null || y < 0 || y > 255 || !world.blockExists(x, y, z)) return false;
        try {
            return world.getTileEntity(x, y, z) != null;
        } catch (Throwable ignored) {
            return true;
        }
    }

    @Override
    public boolean isProtected(int x, int y, int z) {
        if (world == null || y < 1 || y > 255) return true;
        BlockPos3 pos = new BlockPos3(x, y, z);
        try {
            // Vanilla workstations lack a TileEntity, so the terrain sampler's TE exclusion misses them.
            Block existing = block(x, y, z);
            if (existing == net.minecraft.init.Blocks.cauldron || existing == net.minecraft.init.Blocks.crafting_table)
                return true;
            if (PassiveBlacklistStore.get().isBlacklisted(pos)) return true;
            if (ProductionLineStore.get().isBlockedFromPublicMachine(pos)) return true;
            if (!StorageAccessConfig.get().isMachinePartPermitted(pos)) return true;
        } catch (Throwable ignored) {
            // 保护判定失败时保守拒绝改动。
            return true;
        }
        return false;
    }

    @Override
    public boolean isPlayerAt(int x, int y, int z) {
        if (world == null) return false;
        try {
            if (world.playerEntities == null) return false;
            AxisAlignedBB cell = AxisAlignedBB.getBoundingBox(x, y, z, x + 1.0D, y + 1.0D, z + 1.0D);
            for (Object raw : world.playerEntities) {
                if (!(raw instanceof EntityPlayer)) continue;
                EntityPlayer player = (EntityPlayer) raw;
                if (player.boundingBox != null && player.boundingBox.intersectsWith(cell)) return true;
            }
        } catch (Throwable ignored) {
            return true;
        }
        return false;
    }
}
