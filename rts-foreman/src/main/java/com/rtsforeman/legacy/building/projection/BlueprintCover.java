package com.rtsforeman.legacy.building.projection;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.GtMachineInspector;
import gregtech.api.interfaces.tileentity.ICoverable;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.Constants;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.UnaryOperator;

/** 每个面一块板。只保存物品注册名、损伤值和受支持的设置，过滤样品不计入施工耗材。 */
public final class BlueprintCover {
    static final String KEY = "rtsCovers";
    public final ForgeDirection side;
    public final ItemStack stack;
    public final ItemKey key;
    public final NBTTagCompound config;

    BlueprintCover(ForgeDirection side, ItemStack stack, ItemKey key, NBTTagCompound config) {
        this.side = side;
        this.stack = stack;
        this.key = key;
        this.config = config;
    }

    private static BlueprintCover fromItem(ForgeDirection side, ItemStack source, NBTTagCompound config) {
        ItemStack plate = new ItemStack(source.getItem(), 1, source.getItemDamage());
        ItemKey key = ItemKeyAdapter.fromStack(plate);
        if (key == null || !GtMachineInspector.isGregTechCoverItem(plate)) {
            throw new IllegalArgumentException("无法识别覆盖板 " + side);
        }
        return new BlueprintCover(side, plate, key, config);
    }

    public static ItemStack installed(TileEntity te, ForgeDirection side) {
        if (!(te instanceof ICoverable)) return null;
        ICoverable tile = (ICoverable) te;
        if (!tile.getCoverAtSide(side).isValid()) return null;
        ItemStack item = tile.getCoverItemAtSide(side);
        if (item == null || item.getItem() == null) throw new IllegalStateException("覆盖板物品未同步 " + side);
        return item;
    }

    public boolean matches(ItemStack item) {
        return item != null && item.getItem() == stack.getItem() && item.getItemDamage() == stack.getItemDamage();
    }

    public static List<BlueprintCover> capture(TileEntity te) {
        List<BlueprintCover> result = new ArrayList<>();
        for (ForgeDirection side : ForgeDirection.VALID_DIRECTIONS) {
            ItemStack item = installed(te, side);
            if (item != null) result.add(fromItem(side, item, BlueprintCoverConfig.capture(te, side)));
        }
        return result;
    }

    public static void write(NBTTagCompound tag, List<BlueprintCover> covers) {
        if (covers.isEmpty()) return;
        NBTTagList list = new NBTTagList();
        for (BlueprintCover cover : covers) {
            BlueprintCoverConfig.validate(cover.stack, cover.config);
            NBTTagCompound entry = new NBTTagCompound();
            entry.setByte("side", (byte) cover.side.ordinal());
            entry.setString("item", ItemKeyAdapter.getCachedRegistryId(cover.stack.getItem()));
            entry.setInteger("meta", cover.stack.getItemDamage());
            entry.setTag("settings", cover.config.copy());
            list.appendTag(entry);
        }
        tag.setTag(KEY, list);
    }

    public static List<BlueprintCover> read(NBTTagCompound tag, UnaryOperator<ForgeDirection> rotate) {
        if (tag == null || !tag.hasKey(KEY)) return Collections.emptyList();
        NBTTagList list = tag.getTagList(KEY, Constants.NBT.TAG_COMPOUND);
        if (list.tagCount() < 1 || list.tagCount() > 6) throw new IllegalArgumentException("覆盖板数量异常");
        List<BlueprintCover> covers = new ArrayList<>(list.tagCount());
        int used = 0;
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound row = list.getCompoundTagAt(i);
            int side = row.getInteger("side");
            int meta = row.getInteger("meta");
            if (!row.hasKey("side", 99) || side < 0 || side >= 6 || (used & (1 << side)) != 0
                    || !row.hasKey("meta", 99) || meta < 0 || meta >= ItemKey.WILDCARD_META
                    || !row.hasKey("settings", Constants.NBT.TAG_COMPOUND)) {
                throw new IllegalArgumentException("覆盖板朝向重复或数据无效");
            }
            used |= 1 << side;
            String name = row.getString("item");
            Item item = (Item) Item.itemRegistry.getObject(name);
            if (item == null || !name.equals(ItemKeyAdapter.getCachedRegistryId(item))) {
                throw new IllegalArgumentException("未知覆盖板 " + name);
            }
            BlueprintCover cover = fromItem(rotate.apply(ForgeDirection.getOrientation(side)),
                    new ItemStack(item, 1, meta), (NBTTagCompound) row.getCompoundTag("settings").copy());
            BlueprintCoverConfig.validate(cover.stack, cover.config);
            covers.add(cover);
        }
        return Collections.unmodifiableList(covers);
    }

    public static List<ItemStack> materials(NBTTagCompound tag) {
        if (tag == null || !tag.hasKey(KEY)) return Collections.emptyList();
        List<ItemStack> items = new ArrayList<>();
        for (BlueprintCover c : read(tag, UnaryOperator.identity())) items.add(c.stack);
        return items;
    }
}
