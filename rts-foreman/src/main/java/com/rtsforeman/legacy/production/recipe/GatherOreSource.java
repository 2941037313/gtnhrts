package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.GtnhRtsMod;
import cpw.mods.fml.common.Loader;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.api.util.GTOreDictUnificator;
import gregtech.common.WorldgenGTOreLayer;
import gregtech.common.WorldgenGTOreSmallPieces;
import gregtech.common.ores.SmallOreDrops;
import net.minecraft.item.ItemStack;
import net.minecraft.util.StatCollector;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 从 GT5U 的公开世界生成数据收集默认可获取资源：
 * <ul>
 *   <li><b>大矿脉</b>：{@link WorldgenGTOreLayer#sList} 全量（直接按 {@code getAllowedDimensions()} 聚合，
 *       不套 {@code WorldgenQuery} 默认的 Stone 过滤，因此 Asteroid/KuiperBelt 的 5 条 Ice 矿脉也会保留）；
 *       每种材料经 {@code OreDictionary "rawOre"+internalName} 映射到实际粗矿 {@link ItemKey}
 *       （与 {@code InGameRecipeSource.overworldOres} 同一做法；矿辞为空时回退到
 *       {@code IOreMaterial.getPart(rawOre)} / {@code GTOreDictUnificator}，即 FortuneItem 的真实掉落）。</li>
 *   <li><b>小矿</b>：{@link WorldgenGTOreSmallPieces#sList}，掉落取 {@link SmallOreDrops#getDropList(Materials)}
 *       （与 {@code GTOreAdapter.getPotentialDrops} 对 {@code isSmall=true} 的口径一致；
 *       非 Materials 的自定义材料回退 rawOre）。</li>
 *   <li><b>tier</b>：反射 GTNEI {@code DimensionHelper.REGISTRY}（经 DimensionDef 的 dimIdentifier 对应
 *       internalName 再取 tierKey），失败时留空（Entry.tier=null，不猜）。</li>
 * </ul>
 *
 * <p>所有入口都在调用时惰性加载 GT 类并捕获 {@link Throwable}：GT 不存在/未初始化/版本差异时降级为空列表，
 * 不阻断其它来源的默认生成，也不会在类加载期触碰客户端世界。</p>
 */
final class GatherOreSource {
    private GatherOreSource() {}

    private static volatile Map<String, Integer> TIER_CACHE;
    private static volatile List<String> DIMENSION_NAME_CACHE;

    // ------------------------------------------------------------------
    //  大矿脉 / 小矿
    // ------------------------------------------------------------------

    static List<GatherableResources.Entry> collectVeins() {
        List<GatherableResources.Entry> out = new ArrayList<>();
        try {
            if (!isGregTechLoaded()) return out;
            for (WorldgenGTOreLayer layer : WorldgenGTOreLayer.sList) {
                if (layer == null || layer.getWeight() <= 0) continue;
                Set<String> rawDims;
                try {
                    rawDims = layer.getAllowedDimensions();
                } catch (Throwable t) {
                    continue;
                }
                List<String> dims = sanitizeDims(rawDims);
                if (dims.isEmpty()) continue;
                Integer tier = minTierOf(dims);
                String vein = layer.mWorldGenName != null && !layer.mWorldGenName.isEmpty()
                        ? layer.mWorldGenName : layer.getName();
                String note = "GT 矿脉: " + veinLabel(vein);
                addRawOre(out, layer.mPrimary, dims, tier, note);
                addRawOre(out, layer.mSecondary, dims, tier, note);
                addRawOre(out, layer.mBetween, dims, tier, note);
                addRawOre(out, layer.mSporadic, dims, tier, note);
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[GatherableResources] 读取 GT 矿脉失败，跳过 ore_vein 默认项：{}", t.toString());
        }
        return out;
    }

    static List<GatherableResources.Entry> collectSmallOres() {
        List<GatherableResources.Entry> out = new ArrayList<>();
        try {
            if (!isGregTechLoaded()) return out;
            for (WorldgenGTOreSmallPieces piece : WorldgenGTOreSmallPieces.sList) {
                if (piece == null) continue;
                Set<String> rawDims;
                try {
                    rawDims = piece.getAllowedDimensions();
                } catch (Throwable t) {
                    continue;
                }
                List<String> dims = sanitizeDims(rawDims);
                if (dims.isEmpty()) continue;
                IOreMaterial material;
                try {
                    material = piece.getMaterial();
                } catch (Throwable t) {
                    continue;
                }
                if (material == null) continue;
                Integer tier = minTierOf(dims);
                String note = "GT 小矿: " + materialName(material);
                List<ItemStack> drops = new ArrayList<>();
                if (material instanceof Materials) {
                    try {
                        List<ItemStack> list = SmallOreDrops.getDropList((Materials) material);
                        if (list != null) drops.addAll(list);
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.debug("[GatherableResources] 小矿 {} 掉落表读取失败：{}",
                                note, t.toString());
                    }
                }
                if (drops.isEmpty()) {
                    ItemStack raw = rawOreStack(material);
                    if (raw != null) drops.add(raw);
                }
                for (ItemStack stack : drops) {
                    GatherableResources.Entry entry =
                            entryFromStack(stack, GatherableResources.Source.SMALL_ORE, dims, tier, note);
                    if (entry != null) out.add(entry);
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[GatherableResources] 读取 GT 小矿失败，跳过 small_ore 默认项：{}", t.toString());
        }
        return out;
    }

    /** 运行期 GT 矿物数据是否已注册完成：GT 已加载时要求 OreDictionary 中已出现 rawOre* 矿辞。 */
    static boolean isReady() {
        try {
            if (!isGregTechLoaded()) return true;
            String[] names = OreDictionary.getOreNames();
            if (names == null || names.length == 0) return false;
            for (String name : names) {
                if (name != null && name.startsWith("rawOre")) return true;
            }
            return false;
        } catch (Throwable t) {
            // 无法判断时不要永久阻塞生成（测试/无头环境会走到这里）。
            return true;
        }
    }

    private static boolean isGregTechLoaded() {
        try {
            return Loader.isModLoaded("gregtech");
        } catch (Throwable t) {
            return false;
        }
    }

    private static void addRawOre(List<GatherableResources.Entry> out, IOreMaterial material,
                                  List<String> dims, Integer tier, String note) {
        if (material == null) return;
        try {
            String internal = material.getInternalName();
            if (internal == null || internal.isEmpty()) return;
            List<ItemStack> stacks = new ArrayList<>();
            try {
                List<ItemStack> byTag = OreDictionary.getOres("rawOre" + internal);
                if (byTag != null) {
                    for (ItemStack s : byTag) {
                        if (s != null && s.getItem() != null) stacks.add(s);
                    }
                }
            } catch (Throwable ignored) {
                // 矿辞表异常时走下面的实际掉落后备。
            }
            if (stacks.isEmpty()) {
                ItemStack fallback = rawOreStack(material);
                if (fallback != null) stacks.add(fallback);
            }
            for (ItemStack stack : stacks) {
                GatherableResources.Entry entry =
                        entryFromStack(stack, GatherableResources.Source.ORE_VEIN, dims, tier, note);
                if (entry != null) out.add(entry);
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[GatherableResources] 矿脉材料映射失败（{}）：{}", material, t.toString());
        }
    }

    /**
     * FortuneItem 大矿掉落的实际物品：先取材料自身的 rawOre 部件，再回退 GTOreDictUnificator
     * （与 {@code GTOreAdapter.getBigOreDrops} 的调用一致）。
     */
    private static ItemStack rawOreStack(IOreMaterial material) {
        if (material == null) return null;
        try {
            ItemStack raw = material.getPart(OrePrefixes.rawOre, 1);
            if (raw != null && raw.getItem() != null) return raw;
        } catch (Throwable ignored) {}
        try {
            Materials gtMaterial = material.getGTMaterial();
            if (gtMaterial != null) {
                ItemStack raw = GTOreDictUnificator.get(OrePrefixes.rawOre, gtMaterial, 1L);
                if (raw != null && raw.getItem() != null) return raw;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** 把 ItemStack 转成配置条目；任何失败返回 null（跳过该掉落）。 */
    static GatherableResources.Entry entryFromStack(ItemStack stack, GatherableResources.Source source,
                                                   List<String> dimensions, Integer tier, String note) {
        if (stack == null || stack.getItem() == null) return null;
        try {
            ItemStack copy = stack.copy();
            if (copy.stackSize <= 0) copy.stackSize = 1;
            if (copy.getItem() == null) return null;
            ItemKey key = ItemKeyAdapter.fromStack(copy);
            if (key == null) return null;
            String name = key.displayName;
            if (name == null || name.trim().isEmpty()) name = key.registryId;
            return new GatherableResources.Entry(key.canonicalKey(), name, source, dimensions, tier, true, note);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    //  维度 / tier（GTNEI DimensionHelper 反射）
    // ------------------------------------------------------------------

    /**
     * 维度复选列表的“真实注册表维度”名称（DimensionDef 枚举顺序）。
     * galacticgreg 不可用（无头测试/未加载）时返回空列表；调用方会回退到内置常用维度占位。
     */
    static List<String> dimensionDisplayNames() {
        List<String> cached = DIMENSION_NAME_CACHE;
        if (cached != null && !cached.isEmpty()) return cached;
        List<String> built = new ArrayList<>();
        try {
            Class<?> defCls = Class.forName("galacticgreg.api.enums.DimensionDef");
            Object[] defs = defCls.getEnumConstants();
            if (defs != null) {
                for (Object def : defs) {
                    if (def == null) continue;
                    try {
                        Object mdd = defCls.getField("modDimensionDef").get(def);
                        if (mdd == null) continue;
                        Object name = mdd.getClass().getMethod("getDimensionName").invoke(mdd);
                        if (name instanceof String && !((String) name).trim().isEmpty()) {
                            built.add(((String) name).trim());
                        }
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[GatherableResources] DimensionDef 不可用，使用内置常用维度占位：{}", t.toString());
        }
        if (!built.isEmpty()) {
            DIMENSION_NAME_CACHE = Collections.unmodifiableList(built);
        }
        return built;
    }

    /**
     * 归一化维度名 → tier（0..10，来自 GTNEI {@code DimensionHelper} 的 tierKey）。
     * 反射失败时返回空 Map（Entry.tier 留空，不猜测）。
     */
    static Map<String, Integer> dimensionTiers() {
        Map<String, Integer> cached = TIER_CACHE;
        if (cached != null && !cached.isEmpty()) return cached;
        Map<String, Integer> built = buildDimensionTiers();
        if (!built.isEmpty()) {
            TIER_CACHE = Collections.unmodifiableMap(built);
        }
        return built;
    }

    /** 某维度名（DimensionDef 风格）的 tier；未知返回 null。 */
    static Integer tierForDimension(String dimension) {
        if (dimension == null) return null;
        return dimensionTiers().get(GatherableResources.normalizeDimension(dimension));
    }

    private static Map<String, Integer> buildDimensionTiers() {
        Map<String, Integer> out = new LinkedHashMap<>();
        try {
            // 1) DimensionDef: 展示名 -> dimIdentifier（= DimensionHelper 的 internalName，例如 Everglades -> dimensionDarkWorld）
            Map<String, String> defNameToIdentifier = new LinkedHashMap<>();
            try {
                Class<?> defCls = Class.forName("galacticgreg.api.enums.DimensionDef");
                Object[] defs = defCls.getEnumConstants();
                if (defs != null) {
                    for (Object def : defs) {
                        if (def == null) continue;
                        try {
                            Object mdd = defCls.getField("modDimensionDef").get(def);
                            if (mdd == null) continue;
                            Class<?> mddCls = mdd.getClass();
                            String name = str(mddCls.getMethod("getDimensionName").invoke(mdd));
                            String identifier = str(mddCls.getMethod("getDimIdentifier").invoke(mdd));
                            if (name != null && !name.isEmpty()) {
                                defNameToIdentifier.put(name, identifier);
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            } catch (Throwable ignored) {}

            // 2) DimensionHelper.REGISTRY: fullName -> Dimension(fullName,internalName,trimmedName,abbr,tierKey)
            Class<?> helperCls = Class.forName("gtneioreplugin.util.DimensionHelper");
            Object registry = helperCls.getField("REGISTRY").get(null);
            if (registry instanceof Map) {
                for (Object dim : ((Map<?, ?>) registry).values()) {
                    if (dim == null) continue;
                    try {
                        Class<?> dc = dim.getClass();
                        String full = str(dc.getMethod("fullName").invoke(dim));
                        String internal = str(dc.getMethod("internalName").invoke(dim));
                        String trimmed = str(dc.getMethod("trimmedName").invoke(dim));
                        String abbr = str(dc.getMethod("abbr").invoke(dim));
                        Integer tier = parseTierKey(str(dc.getMethod("tierKey").invoke(dim)));
                        if (tier == null) continue;
                        putTier(out, full, tier);
                        putTier(out, internal, tier);
                        putTier(out, trimmed, tier);
                        putTier(out, abbr, tier);
                        for (Map.Entry<String, String> e : defNameToIdentifier.entrySet()) {
                            if (e.getValue() != null && !e.getValue().isEmpty()
                                    && normalize(e.getValue()).equals(normalize(internal))) {
                                putTier(out, e.getKey(), tier);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[GatherableResources] GTNEI DimensionHelper 不可用，tier 留空：{}", t.toString());
        }
        return out;
    }

    private static void putTier(Map<String, Integer> out, String dimension, int tier) {
        if (dimension == null) return;
        String key = normalize(dimension);
        if (!key.isEmpty()) out.putIfAbsent(key, tier);
    }

    private static Integer parseTierKey(String tierKey) {
        if (tierKey == null) return null;
        try {
            int dot = tierKey.lastIndexOf('.');
            String tail = dot >= 0 ? tierKey.substring(dot + 1) : tierKey;
            return Integer.valueOf(Integer.parseInt(tail.trim()));
        } catch (Throwable t) {
            return null;
        }
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    // ------------------------------------------------------------------
    //  小工具
    // ------------------------------------------------------------------

    private static String normalize(String dimension) {
        return GatherableResources.normalizeDimension(dimension);
    }

    private static List<String> sanitizeDims(Set<String> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String d : raw) {
            if (d == null) continue;
            String trimmed = d.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out.isEmpty() ? Collections.emptyList() : new ArrayList<>(out);
    }

    private static Integer minTierOf(List<String> dims) {
        Integer min = null;
        for (String d : dims) {
            Integer tier = tierForDimension(d);
            if (tier == null) continue;
            min = min == null ? tier : Math.min(min, tier);
        }
        return min;
    }

    private static String materialName(IOreMaterial material) {
        try {
            String name = material.getDefaultLocalName();
            if (name != null && !name.isEmpty()) return name;
        } catch (Throwable ignored) {}
        try {
            String name = material.getInternalName();
            if (name != null && !name.isEmpty()) return name;
        } catch (Throwable ignored) {}
        return "?";
    }

    private static String veinLabel(String rawName) {
        if (rawName == null || rawName.isEmpty()) return "?";
        try {
            String[] keys = rawName.startsWith("ore.mix.")
                    ? new String[]{rawName, "GT5U." + rawName}
                    : new String[]{"ore.mix." + rawName, "GT5U.ore.mix." + rawName, rawName};
            for (String key : keys) {
                if (StatCollector.canTranslate(key)) {
                    String translated = StatCollector.translateToLocal(key);
                    if (translated != null && !translated.isEmpty() && !translated.equals(key)) {
                        return translated;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return rawName.startsWith("ore.mix.") ? rawName.substring("ore.mix.".length()) : rawName;
    }
}
