package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.features.crops.CropsNhRegistryBridge;
import cpw.mods.fml.common.Loader;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 从 CropsNH 公开注册表收集可获取的作物产物（{@code source=crop}，不限维度）。
 *
 * <p>{@link CropsNhRegistryBridge} 暴露了作物目录（id/显示名/tier/土壤等），但不暴露每种作物的
 * 产物掉落表；因此这里在 {@code CropsNhRegistryBridge.isAvailable()} 可用时，直接反射同一份
 * {@code CropRegistry.instance.getAllInRegistrationOrder()}，对每张 {@code ICropCard} 调用
 * {@code getDropTable()}（{@code Map<ItemStack, Integer>}）并把产物 ItemStack 转成 {@link ItemKey}。
 * 作物 id 的 {@code weed}/{@code migrator} 跳过（与桥接层目录口径一致），作物 tier 写入 note（不占用
 * 电压 tier 字段）。CropsNH 不存在/未初始化/异常时降级为空列表，不影响其它默认来源。</p>
 */
final class GatherCropSource {
    private GatherCropSource() {}

    /** Existing POM files keep one or more CropsNH tiers in a merged note.
     * These are farming levels, independent of the entry's dimension tier. */
    static Integer minimumLevel(GatherableResources.Entry entry) {
        if (entry.source!=GatherableResources.Source.CROP || entry.note==null) return null;
        var match=java.util.regex.Pattern.compile("(?i)\\(tier\\s+([0-9]{1,4})\\)").matcher(entry.note);
        Integer best=null;
        while (match.find()) {
            int level=Integer.parseInt(match.group(1));
            if (best==null || level<best) best=level;
        }
        return best;
    }

    static List<GatherableResources.Entry> collect() {
        List<GatherableResources.Entry> out = new ArrayList<>();
        try {
            if (!isCropsNhLoaded()) return out;
            Class<?> registryClass = Class.forName("com.gtnewhorizon.cropsnh.farming.registries.CropRegistry");
            Object registry = registryClass.getField("instance").get(null);
            if (registry == null) return out;
            Object all = registryClass.getMethod("getAllInRegistrationOrder").invoke(registry);
            if (!(all instanceof Iterable)) return out;

            Class<?> cardClass = Class.forName("com.gtnewhorizon.cropsnh.api.ICropCard");
            Method getId = cardClass.getMethod("getId");
            Method getTier = cardClass.getMethod("getTier");
            Method getDropTable = cardClass.getMethod("getDropTable");

            for (Object card : (Iterable<?>) all) {
                if (card == null) continue;
                String id;
                try {
                    id = String.valueOf(getId.invoke(card));
                } catch (Throwable t) {
                    continue;
                }
                if (id == null || id.isEmpty() || "null".equals(id)) continue;
                String tail = id;
                int colon = id.lastIndexOf(':');
                if (colon >= 0) tail = id.substring(colon + 1);
                String tailLower = tail.toLowerCase(Locale.ROOT);
                if ("weed".equals(tailLower) || "migrator".equals(tailLower)) continue;

                Integer cropTier = null;
                try {
                    Object tier = getTier.invoke(card);
                    if (tier instanceof Number) cropTier = ((Number) tier).intValue();
                } catch (Throwable ignored) {}

                Object dropsObj;
                try {
                    dropsObj = getDropTable.invoke(card);
                } catch (Throwable t) {
                    continue;
                }
                if (!(dropsObj instanceof Map)) continue;
                String note = "CropsNH 作物: " + id + (cropTier==null?"":" (tier " + cropTier + ")");
                for (Object key : ((Map<?, ?>) dropsObj).keySet()) {
                    if (!(key instanceof ItemStack)) continue;
                    ItemStack stack = (ItemStack) key;
                    if (stack.getItem() == null) continue;
                    GatherableResources.Entry entry = GatherOreSource.entryFromStack(
                            stack, GatherableResources.Source.CROP, Collections.emptyList(), null, note);
                    if (entry != null) out.add(entry);
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[GatherableResources] 读取 CropsNH 作物/产物失败，跳过 crop 默认项：{}", t.toString());
        }
        return out;
    }

    /** CropsNH 已加载且桥接层可用时，注册表非空才算就绪；否则不阻塞默认生成。 */
    static boolean isReady() {
        try {
            if (!isCropsNhLoaded()) return true;
            if (!CropsNhRegistryBridge.isAvailable()) return true;
            Class<?> registryClass = Class.forName("com.gtnewhorizon.cropsnh.farming.registries.CropRegistry");
            Object registry = registryClass.getField("instance").get(null);
            if (registry == null) return false;
            Object all = registryClass.getMethod("getAllInRegistrationOrder").invoke(registry);
            if (all instanceof Collection) return !((Collection<?>) all).isEmpty();
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean isCropsNhLoaded() {
        try {
            return Loader.isModLoaded("cropsnh");
        } catch (Throwable t) {
            return false;
        }
    }
}
