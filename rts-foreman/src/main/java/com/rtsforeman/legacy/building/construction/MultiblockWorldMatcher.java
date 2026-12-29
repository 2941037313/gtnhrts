package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.building.projection.MultiblockStructureExtractor;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;

/**
 * S3：把 {@link MultiblockSitePlanner.BlockMatcher} 接到真实 Minecraft 世界。
 *
 * <p>普通方块按「期望物品 vs 世界方块」比对（复用 {@link ProjectionManager#matchesWorldBlock}）；
 * GT 机器（gregtech:gt.blockmachines）按 MetaTileID 比对（该 helper 已处理）。
 * 单独成类，保证无 GT/无头的纯逻辑测试不会因链接 gregtech 类而失败。</p>
 */
final class MultiblockWorldMatcher {
    private MultiblockWorldMatcher() {
    }

    static MultiblockSitePlanner.BlockMatcher forWorld(final World world) {
        final Map<String, ItemStack> prototypes = new HashMap<>();
        return new MultiblockSitePlanner.BlockMatcher() {
            @Override
            public boolean matches(int x, int y, int z, MultiblockStructureExtractor.BlockSpec spec) {
                if (world == null || spec == null) return false;
                String k = spec.registryId + "@" + spec.meta;
                ItemStack proto;
                if (prototypes.containsKey(k)) {
                    proto = prototypes.get(k);
                } else {
                    proto = null;
                    try {
                        proto = ItemKeyAdapter.toStack(
                                ItemKey.of(spec.registryId, spec.meta, spec.displayName));
                    } catch (Throwable ignored) {
                    }
                    prototypes.put(k, proto);
                }
                if (proto == null) return false;
                try {
                    return ProjectionManager.matchesWorldBlock(world, new BlockPos3(x, y, z), proto);
                } catch (Throwable ignored) {
                    return false;
                }
            }

            @Override
            public boolean isGtMachine(int x, int y, int z) {
                try {
                    if (world == null) return false;
                    TileEntity te = world.getTileEntity(x, y, z);
                    if (!(te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity)) return false;
                    Object machine =
                            ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) te).getMetaTileEntity();
                    return machine != null
                            && !(machine instanceof gregtech.api.metatileentity.implementations.MTEMultiBlockBase);
                } catch (Throwable ignored) {
                    return false;
                }
            }
        };
    }
}
