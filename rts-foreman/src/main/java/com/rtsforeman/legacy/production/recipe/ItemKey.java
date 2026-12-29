package com.rtsforeman.legacy.production.recipe;

import java.util.Collections;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 与 Minecraft 原生 ItemStack/FluidStack 解耦的纯不可变物品或流体标识，
 * 使生产规划器无论在游戏内还是在无头 JUnit 单元测试中都能确定性运行。
 * 流体统一采用 {@code registryId = "fluid:<fluidName>"}，数量单位为毫桶（mB / L）。
 */
public final class ItemKey {
    static final String NEI_FLUID_DISPLAY_ID = "NotEnoughItems:neiFluidDisplay";
    private static final String LEGACY_NEI_FLUID_PREFIX = NEI_FLUID_DISPLAY_ID + "#fluid=";
    public static final int WILDCARD_META = 32767;
    public static final String FLUID_PREFIX = "fluid:";
    /** 匠魂冶炼炉内部熔融金属/液体的虚拟流体键前缀（绝不会灌装进 GT 流体单元）。 */
    public static final String SMELTERY_FLUID_PREFIX = "ticfluid:";

    private static final byte KIND_SOLID = 0;
    private static final byte KIND_FLUID = 1;
    private static final byte KIND_SMELTERY_FLUID = 2;

    public final String registryId;
    public final int meta;
    public final String displayName;
    public final Set<String> oreTags;
    /** Total usable crafts observed in this stock entry, never part of recipe identity. */
    public final int remainingCraftUses;
    private final transient List<ToolFacts> observations;

    public List<ToolFacts> tools() { return observations == null ? List.of() : observations; }

    public ItemKey withTools(List<ToolFacts> facts) {
        long uses = 0;
        for (ToolFacts f : facts) {
            if (f.uses < 0) { uses = -1; break; }
            uses = Math.min(Integer.MAX_VALUE, uses + (long) f.uses * f.copies);
        }
        return new ItemKey(registryId, meta, displayName, oreTags, (int) uses, List.copyOf(facts));
    }

    public static int observationHash(java.util.Map<ItemKey,Integer> stock) {
        int hash = 0;
        for (ItemKey k : stock.keySet()) if (!k.tools().isEmpty() || k.remainingCraftUses >= 0)
            hash += Objects.hash(k, k.remainingCraftUses, k.tools());
        return hash;
    }

    public ItemKey withCraftUses(int uses) {
        return new ItemKey(registryId, meta, displayName, oreTags, Math.max(-1, uses));
    }

    /** Count equality alone misses a tool replaced or damaged in place. */
    public static boolean sameObservedStock(java.util.Map<ItemKey, Integer> current, java.util.Map<ItemKey, Integer> previous) {
        if (current == previous) return true;
        if (current == null || !current.equals(previous)) return false;
        java.util.Map<ItemKey,List<ToolFacts>> tools = new java.util.HashMap<>();
        for (ItemKey k : current.keySet()) if (!k.tools().isEmpty()) tools.put(k,k.tools());
        for (ItemKey k : previous.keySet()) if (!k.tools().isEmpty() && !tools.remove(k,k.tools())) return false;
        if (!tools.isEmpty()) return false;
        java.util.Map<ItemKey, Integer> uses = null;
        for (ItemKey key : current.keySet()) {
            if (key.remainingCraftUses < 0) continue;
            if (uses == null) uses = new java.util.HashMap<>();
            uses.put(key, key.remainingCraftUses);
        }
        for (ItemKey key : previous.keySet()) {
            if (key.remainingCraftUses >= 0 && (uses == null || !uses.remove(key, key.remainingCraftUses))) return false;
        }
        return uses == null || uses.isEmpty();
    }

    public static void mergeStock(java.util.Map<ItemKey, Integer> counts, ItemKey key, int count) {
        if (count <= 0) return;
        int previous = counts.getOrDefault(key, 0);
        if (previous > 0 && (key.remainingCraftUses >= 0 || !key.tools().isEmpty())) {
            for (ItemKey existing : counts.keySet()) {
                if (!existing.equals(key)) continue;
                if (!existing.tools().isEmpty() || !key.tools().isEmpty()) {
                    var all = new java.util.ArrayList<>(existing.tools());
                    all.addAll(key.tools());
                    key = key.withTools(all);
                } else key = key.withCraftUses(existing.remainingCraftUses < 0 ? -1 :
                        (int) Math.min(Integer.MAX_VALUE, (long) existing.remainingCraftUses + key.remainingCraftUses));
                break;
            }
            counts.remove(key);
        }
        counts.put(key, (int) Math.min(1_000_000_000L, (long) previous + count));
    }

    private final int cachedHash;
    private final byte kind;
    private final String fluidName;
    private final String canonicalKey;

    public ItemKey(String registryId, int meta) {
        this(registryId, meta,
                registryId != null && meta != 0 && meta != WILDCARD_META ? (registryId + ":" + meta) : registryId,
                Collections.emptySet(), true);
    }

    public ItemKey(String registryId, int meta, String displayName, Set<String> oreTags) {
        this(registryId, meta, displayName,
                oreTags == null || oreTags.isEmpty()
                        ? Collections.emptySet()
                        : Collections.unmodifiableSet(new LinkedHashSet<>(oreTags)),
                true);
    }

    /** 包级私有构造器：直接接收来自 {@link ItemKeyAdapter} 的不可变 {@code oreTags} 集合。 */
    ItemKey(String registryId, int meta, String displayName, Set<String> trustedImmutableOreTags, boolean trusted) {
        this(registryId, meta, displayName, trustedImmutableOreTags, -1);
    }

    private ItemKey(String registryId, int meta, String displayName, Set<String> trustedImmutableOreTags, int uses) {
        this(registryId, meta, displayName, trustedImmutableOreTags, uses, List.of());
    }

    private ItemKey(String registryId, int meta, String displayName, Set<String> trustedImmutableOreTags,
                    int uses, List<ToolFacts> observations) {
        this.observations = observations;
        this.remainingCraftUses = uses;
        this.registryId = Objects.requireNonNull(registryId, "registryId");
        this.meta = meta;
        this.displayName = displayName == null || displayName.isEmpty() ? registryId : displayName;
        this.oreTags = trustedImmutableOreTags == null ? Collections.emptySet() : trustedImmutableOreTags;
        this.cachedHash = 31 * this.registryId.hashCode() + this.meta;
        if (this.registryId.startsWith(FLUID_PREFIX)) {
            this.kind = KIND_FLUID;
            this.fluidName = this.registryId.substring(FLUID_PREFIX.length());
        } else if (this.registryId.startsWith(SMELTERY_FLUID_PREFIX)) {
            this.kind = KIND_SMELTERY_FLUID;
            this.fluidName = this.registryId.substring(SMELTERY_FLUID_PREFIX.length());
        } else {
            this.kind = KIND_SOLID;
            this.fluidName = null;
        }
        this.canonicalKey = this.registryId + "@" + this.meta;
    }

    public static ItemKey of(String registryId, int meta, String displayName) {
        return new ItemKey(registryId, meta, displayName, Collections.emptySet(), true);
    }

    public static ItemKey of(String registryId, int meta) {
        return new ItemKey(registryId, meta);
    }

    public static ItemKey of(String registryId) {
        return new ItemKey(registryId, 0);
    }

    public static ItemKey fluid(String fluidName, String displayName) {
        String norm = Objects.requireNonNull(fluidName, "fluidName").toLowerCase(Locale.ROOT);
        return new ItemKey(FLUID_PREFIX + norm, 0,
                displayName != null && !displayName.isEmpty() ? displayName : fluidName,
                Collections.emptySet(), true);
    }

    public static ItemKey fluid(String fluidName) {
        return fluid(fluidName, fluidName);
    }

    public boolean isFluid() {
        return kind == KIND_FLUID;
    }

    public boolean isFilledWaterBucket() {
        return "minecraft:water_bucket".equals(registryId)
                || "IguanaTweaksTConstruct:clayBucketWater".equals(registryId);
    }

    /** 前期打水、拌混凝土和砌耐火砖时共用的背包桶位。 */
    public boolean isWaterOrConcreteBucket() {
        return isFilledWaterBucket() || "dreamcraft:dreamcraft_Concrete_bucket".equals(registryId)
                || "IguanaTweaksTConstruct:clayBucketConcrete".equals(registryId);
    }

    public String getFluidName() {
        return kind == KIND_FLUID ? fluidName : null;
    }

    public static ItemKey smelteryFluid(String fluidName, String displayName) {
        String norm = Objects.requireNonNull(fluidName, "fluidName").toLowerCase(Locale.ROOT);
        return new ItemKey(SMELTERY_FLUID_PREFIX + norm, 0,
                displayName != null && !displayName.isEmpty() ? displayName : fluidName,
                Collections.emptySet(), true);
    }

    public static ItemKey smelteryFluid(String fluidName) {
        return smelteryFluid(fluidName, fluidName);
    }

    public boolean isSmelteryFluid() {
        return kind == KIND_SMELTERY_FLUID;
    }

    public String getSmelteryFluidName() {
        return kind == KIND_SMELTERY_FLUID ? fluidName : null;
    }

    /**
     * 检查当前具体物品是否满足模式键 {@code pattern}（支持通配符损伤值匹配）。
     */
    public boolean matches(ItemKey pattern) {
        if (pattern == null) return false;
        if (this == pattern) return true;
        // 注册名完全一致时，任一方为通配损伤值 WILDCARD_META 或双方损伤值相等即匹配（避免通配键与具体键因预缓存哈希不同而被误拒）
        if (this.registryId.equals(pattern.registryId)) {
            return pattern.meta == WILDCARD_META || this.meta == WILDCARD_META || this.meta == pattern.meta;
        }
        // FIX-012：已组装带 #tic=h,r... NBT 签名的匠魂工具（meta=0）可满足不含 '#' 后缀的裸匠魂工具通配/零损模式（如 TConstruct:chisel@32767）
        if ((pattern.meta == WILDCARD_META || pattern.meta == 0) && pattern.registryId.indexOf('#') < 0) {
            int ticIdx = this.registryId.indexOf("#tic=");
            if (ticIdx == pattern.registryId.length()
                    && this.registryId.regionMatches(0, pattern.registryId, 0, ticIdx)) {
                return true;
            }
        }
        return false;
    }

    public boolean hasOreTag(String tag) {
        return oreTags.contains(tag);
    }

    public String canonicalKey() {
        return canonicalKey;
    }

    /** 老版本把 NEI 流体图标存成了带液体的物品。恢复目标时只修正这种图标。 */
    public static ItemKey fromSavedTarget(String id, int meta, String name) {
        if (id.startsWith(LEGACY_NEI_FLUID_PREFIX) && id.length() > LEGACY_NEI_FLUID_PREFIX.length()) {
            return fluid(id.substring(LEGACY_NEI_FLUID_PREFIX.length()), name);
        }
        return name == null ? of(id, meta) : of(id, meta, name);
    }

    public static ItemKey fromCanonicalKey(String canonical) {
        if (canonical == null || canonical.isEmpty()) return null;
        int at = canonical.lastIndexOf('@');
        if (at <= 0) return fromSavedTarget(canonical, 0, null);
        String reg = canonical.substring(0, at);
        int m = 0;
        try {
            m = Integer.parseInt(canonical.substring(at + 1));
        } catch (NumberFormatException ignored) {}
        return fromSavedTarget(reg, m, null);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ItemKey)) return false;
        ItemKey that = (ItemKey) o;
        if (this.cachedHash != that.cachedHash) return false;
        return this.meta == that.meta && this.registryId.equals(that.registryId);
    }

    @Override
    public int hashCode() {
        return cachedHash;
    }

    @Override
    public String toString() {
        if (kind == KIND_FLUID) {
            return displayName + " (fluid:" + fluidName + ")";
        }
        if (kind == KIND_SMELTERY_FLUID) {
            return displayName + " (ticfluid:" + fluidName + ")";
        }
        return displayName + " (" + registryId + (meta != 0 ? ":" + meta : "") + ")";
    }
}
