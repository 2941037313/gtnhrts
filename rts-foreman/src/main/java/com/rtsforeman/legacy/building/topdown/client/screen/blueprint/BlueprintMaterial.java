package com.rtsforeman.legacy.building.topdown.client.screen.blueprint;

import com.rtsforeman.legacy.building.topdown.common.blueprint.material.BlueprintMaterialResolver;
import com.rtsforeman.legacy.building.topdown.common.blueprint.model.RtsBlueprint;
import com.rtsforeman.legacy.building.topdown.common.blueprint.model.RtsBlueprintBlock;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import com.rtsforeman.legacy.building.topdown.platform.registry.RtsRegistries;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import gregtech.api.GregTechAPI;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 蓝图中的一种放置物。相同注册名下的不同机器、线圈和机壳各占一行。 */
public final class BlueprintMaterial {
    private static final String GT_MACHINES = "gregtech:gt.blockmachines";

    private final ItemStack prototype;
    private final String id;
    private final boolean missing;
    private int count;
    private int coverCount;

    private BlueprintMaterial(ItemStack prototype, String id, boolean missing) {
        this.prototype = prototype;
        this.id = id;
        this.missing = missing;
    }

    public int count() { return count; }
    int coverCount() { return coverCount; }
    public ItemStack preview() { return prototype == null ? null : prototype.copy(); }
    boolean isMissing() { return missing; }
    boolean isPlaceable() { return prototype != null; }
    String iconId() { return prototype == null ? "" : id; }

    /** 仓库总表只按注册名汇总。仅无变种的普通物品才可直接用该总数。 */
    String singleVariantId() {
        if (prototype == null || prototype.getItem().getHasSubtypes() || prototype.getItemDamage() != 0) return null;
        int at = id.lastIndexOf('@');
        return at > 0 ? id.substring(0, at) : null;
    }

    public String displayName() {
        if (missing) return RtsI18n.zhEn("缺失或版本不明  ", "Missing or unknown variant  ") + id;
        if (prototype == null) {
            if (GT_MACHINES.equals(id)) return RtsI18n.zhEn("未识别的 GT 机器（mID 缺失或无效）",
                    "Unknown GT machine (missing or invalid mID)");
            return RtsI18n.zhEn("需手动处理  ", "Manual placement  ") + id;
        }
        String name;
        try {
            name = displayNameOrId(prototype.getDisplayName(), id);
        } catch (RuntimeException | LinkageError ignored) {
            name = id;
        }
        if (coverCount == 0) return name;
        return coverCount == count
                ? RtsI18n.zhEn("覆盖板 · ", "Cover · ") + name
                : name + RtsI18n.zhEn("（含覆盖板 ×" + coverCount + "）", " (incl. " + coverCount + " covers)");
    }

    static String displayNameOrId(String name, String id) {
        if (name == null || name.trim().isEmpty() || name.trim().endsWith(".name")) return id;
        return name;
    }

    /** 只在加载蓝图时合并一次。渲染和缺料统计只需遍历不同材料。 */
    static List<BlueprintMaterial> collect(RtsBlueprint blueprint) {
        Map<String, BlueprintMaterial> rows = new LinkedHashMap<>();
        for (RtsBlueprintBlock block : blueprint.blocks()) {
            ItemStack stack = resolveStack(block, block.state());
            String id;
            if (stack != null) {
                id = iconId(stack);
            } else if (block.isMissingBlock()) {
                id = block.missingBlockId();
            } else {
                ResourceLocation blockId = RtsRegistries.BLOCKS.getKey(block.state().getBlock());
                id = String.valueOf(blockId);
                if (!GT_MACHINES.equals(id)) id += "@" + block.state().getMetadata();
            }
            add(rows, stack, id, block.isMissingBlock(), false);
            for (ItemStack cover : BlueprintMaterialResolver.coverMaterials(block)) {
                add(rows, cover, iconId(cover), false, true);
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(rows.values()));
    }

    // 同一种板既能当方块又能贴在机器上时，共用库存额度。每个安装面只需一件。
    static void add(Map<String, BlueprintMaterial> rows, ItemStack stack, String id, boolean missing, boolean cover) {
        String key = (stack == null ? (missing ? "missing:" : "manual:") : "item:") + id;
        BlueprintMaterial row = rows.computeIfAbsent(key, ignored -> new BlueprintMaterial(stack, id, missing));
        row.count++;
        if (cover) row.coverCount++;
    }

    /**
     * 材料清单和实际投影共用这一条规则。GT 机器方块的世界 metadata 仅表示底座类型，
     * 机器物品的 damage 来自方块实体 mID。不能把导入文件声明的物品或整份 NBT 直接拿来放置。
     */
    public static ItemStack resolveStack(RtsBlueprintBlock block, BlockState state) {
        if (block == null || block.isMissingBlock() || state == null || block.state() == null) return null;
        Block type = state.getBlock();
        if (type == null || type == Blocks.air || type != block.state().getBlock()
                || state.getMaterial() == Material.water || state.getMaterial() == Material.lava) return null;
        Item item = Item.getItemFromBlock(type);
        if (item == null) return null;
        ResourceLocation id = RtsRegistries.ITEMS.getKey(item);
        if (id == null) return null;
        try {
            int damage;
            if (GT_MACHINES.equals(id.toString())) {
                damage = machineId(block.blockEntityTag());
                if (damage <= 0 || damage >= GregTechAPI.METATILEENTITIES.length
                        || GregTechAPI.METATILEENTITIES[damage] == null) return null;
            } else {
                // 例如木头的朝向位、GT 线圈的工作状态不属于物品种类。
                damage = type.damageDropped(state.getMetadata());
            }
            return damage < 0 || damage >= Short.MAX_VALUE ? null : new ItemStack(item, 1, damage);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    static int machineId(NBTTagCompound tag) {
        if (tag == null || !(tag.hasKey("mID", 3) || tag.hasKey("mID", 2))) return -1;
        int id = tag.getInteger("mID");
        return id > 0 && id < Short.MAX_VALUE ? id : -1;
    }

    static String iconId(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return "";
        ResourceLocation id = RtsRegistries.ITEMS.getKey(stack.getItem());
        return id == null ? "" : id + "@" + stack.getItemDamage();
    }

    static ItemStack fromIconId(String id) {
        ItemKey key = ItemKey.fromCanonicalKey(id);
        if (key == null) return null;
        Item item = RtsRegistries.ITEMS.getValue(new ResourceLocation(key.registryId));
        return item == null ? null : new ItemStack(item, 1, key.meta);
    }
}
