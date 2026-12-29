package com.rtsforeman.legacy.building.topdown.common.blueprint.material;

import com.rtsforeman.legacy.building.projection.BlueprintCover;
import com.rtsforeman.legacy.building.topdown.common.blueprint.model.RtsBlueprintBlock;
import net.minecraft.block.Block;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;

import java.util.Collections;
import java.util.List;

/** 从可信方块状态推导建造材料，不相信导入文件自行声明的材料 ID。 */
public final class BlueprintMaterialResolver {
    private BlueprintMaterialResolver() {}

    /** 只统计 GT 机器实际需要安装的板。过滤样品是设置，不消耗对应物品。 */
    public static List<ItemStack> coverMaterials(RtsBlueprintBlock block) {
        if (block == null || block.isMissingBlock() || block.state() == null
                || !block.blockEntityTag().hasKey("mID", 99)
                || !"gregtech:gt.blockmachines".equals(Block.blockRegistry.getNameForObject(block.state().getBlock()))) {
            return Collections.emptyList();
        }
        return BlueprintCover.materials(block.blockEntityTag());
    }

    public static List<ResourceLocation> materialItemIds(BlockState state) {
        Item item = materialItem(state);
        ResourceLocation id = com.rtsforeman.legacy.building.topdown.platform.registry.RtsRegistries.ITEMS.getNameForObject(item);
        return item == null || id == null
                ? Collections.<ResourceLocation>emptyList()
                : Collections.singletonList(id);
    }

    public static Item materialItem(BlockState state) {
        if (state == null || state.getBlock() == Blocks.air) return null;
        Block block = state.getBlock();
        if (block == Blocks.farmland || block == Blocks.grass) return Item.getItemFromBlock(Blocks.dirt);
        if (block == Blocks.tallgrass || block == Blocks.double_plant) return Item.getItemFromBlock(block);
        Item item = Item.getItemFromBlock(block);
        return item == null ? null : item;
    }
}
