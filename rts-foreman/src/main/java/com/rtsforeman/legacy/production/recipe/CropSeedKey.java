package com.rtsforeman.legacy.production.recipe;

import net.minecraft.nbt.NBTTagCompound;

/** 种子袋的库存标识。只在创建库存预览时还原标签，不写入玩家手中的物品。 */
public final class CropSeedKey {
    private CropSeedKey() {}

    static String suffix(NBTTagCompound tag) {
        String crop = tag.getString("crop");
        if (crop.isEmpty() || crop.indexOf('#') >= 0 || crop.indexOf('@') >= 0 || crop.indexOf(',') >= 0) return "";
        NBTTagCompound stats = tag.hasKey("stats", 10) ? tag.getCompoundTag("stats") : tag;
        return "#seed=" + crop + "," + stats.getByte("gr") + "," + stats.getByte("ga") + "," + stats.getByte("re")
                + (stats.getBoolean("scan") ? ",1" : "");
    }

    /** 从仓储快照读取种子，不依赖物品注册表能否重建预览栈。 */
    public static NBTTagCompound fromKey(ItemKey key) {
        String reg = key == null ? "" : key.registryId;
        String prefix = "cropsnh:genericSeed";
        if (!reg.regionMatches(true, 0, prefix, 0, prefix.length()) || !reg.startsWith("#seed=", prefix.length())) return null;
        return decode(reg.substring(prefix.length()));
    }

    static NBTTagCompound decode(String suffix) {
        if (!suffix.startsWith("#seed=")) return null;
        String[] fields = suffix.substring(6).split(",", -1);
        // 老缓存未记录鉴定状态，按未鉴定处理，重扫后以实物为准。
        if (fields.length != 4 && !(fields.length == 5 && "1".equals(fields[4]))) return null;
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString("crop", fields[0]);
        try {
            tag.setByte("gr", Byte.parseByte(fields[1]));
            tag.setByte("ga", Byte.parseByte(fields[2]));
            tag.setByte("re", Byte.parseByte(fields[3]));
        } catch (NumberFormatException ignored) {
            return null;
        }
        tag.setBoolean("scan", fields.length == 5);
        return suffix.equals(suffix(tag)) ? tag : null;
    }
}
