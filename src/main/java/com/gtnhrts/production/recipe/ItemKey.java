package com.gtnhrts.production.recipe;

import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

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
    // 耐久和品种在旧版 MC 共用损伤值。只用于解释索引的通配值，不改变物品匹配、哈希和存档。
    private final transient boolean damageOnly;

    public boolean hasVariantWildcard() {
        return meta == WILDCARD_META && !damageOnly;
    }
    public final String displayName;
    public final Set<String> oreTags;
    /** Total usable crafts observed in this stock entry, never part of recipe identity. */
    public final int remainingCraftUses;
    // 流体键记录背包分装，实体键记录实测大罐。两者均不影响身份、存档或流体总数。
    record CarriedCell(int amount, int count, boolean largeGt, int capacity) {
        CarriedCell(int amount, int count, boolean largeGt) { this(amount, count, largeGt, 0); }
    }

    public ItemKey withBulkContents(int capacity, int amount, int count) {
        if (isFluid() || !registryId.contains("#fluid=") || registryId.endsWith("#fluid=")
                || capacity <= 1000 || amount <= 0 || amount > capacity || count <= 0)
            return this;
        return new ItemKey(registryId, meta, displayName, oreTags, remainingCraftUses,
                List.of(new CarriedCell(amount, count, false, capacity)), damageOnly);
    }

    List<CarriedCell> bulkContents() {
        return isFluid() || carriedCells == null ? List.of() : carriedCells;
    }
    // 装量相同时先用普通单元，让后续工序仍有可控量的 GT 大单元。
    private static final Comparator<CarriedCell> BY_AMOUNT = Comparator.comparingInt(CarriedCell::amount)
            .thenComparingInt(cell -> cell.largeGt ? 1 : 0).thenComparingInt(CarriedCell::capacity);
    private final transient List<CarriedCell> carriedCells;

    public ItemKey withCraftUses(int uses) {
        return new ItemKey(registryId, meta, displayName, oreTags, Math.max(-1, uses), null, damageOnly);
    }

    public ItemKey withCarriedGtCell(int amount) {
        return withCarriedCell(amount, 1, true);
    }

    public ItemKey withCarriedCell(int amount, int count, boolean largeGt) {
        if (!isFluid() || amount <= 0 || count <= 0 || largeGt && count != 1)
            throw new IllegalArgumentException("Invalid carried fluid");
        return new ItemKey(registryId, meta, displayName, oreTags, -1,
                List.of(new CarriedCell(amount, count, largeGt)));
    }

    static Map<ItemKey, List<CarriedCell>> observedCells(Map<ItemKey, Integer> stock, Predicate<ItemKey> relevant) {
        Map<ItemKey, List<CarriedCell>> cells = null;
        for (ItemKey key : stock.keySet()) {
            if (key == null || key.carriedCells == null || !relevant.test(key)) continue;
            if (cells == null) cells = new HashMap<>();
            cells.put(key, key.carriedCells);
        }
        return cells == null ? Collections.emptyMap() : cells;
    }

    /** 执行器选能一次供足的最小单元，不把多只小单元的读数相加。 */
    private int supplyingCell(int required, int perBatch) {
        if (isFluid() && carriedCells != null && required > 0) {
            for (int i = 0; i < carriedCells.size(); i++) {
                var cell = carriedCells.get(i);
                if (cell.amount > SolidifierCycle.MAX_CELL_MB) break;
                if (cell.amount < required) continue;
                // 普通单元只能在现有控量工序里优先供足，余量不得再开一批。
                if (cell.largeGt || cell.amount - required < perBatch) return i;
            }
        }
        return -1;
    }

    boolean canMeterFromCell(int required) { return supplyingCell(required, 0) >= 0; }

    boolean canMeterFromCell(int required, int capacity) {
        int index = supplyingCell(required, 0);
        return index >= 0 && carriedCells.get(index).amount <= capacity;
    }

    /** 库存总数已由原有逻辑扣减。只更新可再次供料的单件装量，随搜索快照一起回滚。 */
    ItemKey reserveCarriedFluid(Map<ItemKey, Integer> stock, int used, int perBatch) {
        if (carriedCells == null || used <= 0) return this;
        Integer remaining = stock.remove(this);
        if (remaining == null) return this;
        int index = supplyingCell(used, perBatch);
        List<CarriedCell> after = null;
        if (index >= 0 && remaining > 0) {
            var cells = new java.util.ArrayList<>(carriedCells);
            var selected = cells.remove(index);
            if (selected.count > 1) cells.add(new CarriedCell(selected.amount, selected.count - 1, false));
            int rest = selected.amount - used;
            if (rest > 0) cells.add(new CarriedCell(rest, 1, selected.largeGt));
            cells.sort(BY_AMOUNT);
            if (!cells.isEmpty()) after = List.copyOf(cells);
        }
        var updated = new ItemKey(registryId, meta, displayName, oreTags, -1, after);
        stock.put(updated, remaining);
        return updated;
    }

    /** Count equality alone misses a tool replaced or damaged in place. */
    public static boolean sameObservedStock(Map<ItemKey, Integer> current, Map<ItemKey, Integer> previous) {
        return current == previous || current != null && current.equals(previous)
                && observedUses(current, key -> true).equals(observedUses(previous, key -> true))
                && observedCells(current, key -> true).equals(observedCells(previous, key -> true));
    }

    // 耐久不参与配方匹配，但缓存或开工检查需要知道同一件工具还能使用多少次。
    static Map<ItemKey, Integer> observedUses(Map<ItemKey, Integer> stock, Predicate<ItemKey> relevant) {
        Map<ItemKey, Integer> uses = null;
        for (ItemKey key : stock.keySet()) {
            if (key == null || key.remainingCraftUses < 0 || !relevant.test(key)) continue;
            if (uses == null) uses = new HashMap<>();
            uses.put(key, key.remainingCraftUses);
        }
        return uses == null ? Collections.emptyMap() : uses;
    }

    public static void mergeStock(Map<ItemKey, Integer> counts, ItemKey key, int count) {
        if (count <= 0) return;
        int previous = counts.getOrDefault(key, 0);
        if (previous > 0 && (key.remainingCraftUses >= 0 || key.carriedCells != null)) {
            for (ItemKey existing : counts.keySet()) {
                if (!existing.equals(key)) continue;
                if (key.carriedCells != null) {
                    if (existing.carriedCells != null) {
                        var cells = new java.util.ArrayList<>(existing.carriedCells);
                        cells.addAll(key.carriedCells);
                        cells.sort(BY_AMOUNT);
                        key = new ItemKey(key.registryId, key.meta, key.displayName, key.oreTags, -1, List.copyOf(cells));
                    }
                    break;
                }
                key = key.withCraftUses(existing.remainingCraftUses < 0 ? -1 :
                        (int) Math.min(Integer.MAX_VALUE, (long) existing.remainingCraftUses + key.remainingCraftUses));
                break;
            }
        }
        // 任意来源未提供总耐久时保持未知。普通 put 会保留第一个相等键上的旧耐久。
        // 仓储补入同名液体时只加总量，保留先放入的随身单元观测。
        boolean keepObservation = key.carriedCells == null && (key.isFluid() || key.registryId.contains("#fluid="));
        if (previous > 0 && !keepObservation) counts.remove(key);
        counts.put(key, (int) Math.min(1_000_000_000L, (long) previous + count));
    }

    private final int cachedHash;
    private final byte kind;
    private final String fluidName;
    private final String canonicalKey;

    public ItemKey(String registryId, int meta) {
        this(registryId, meta,
                registryId != null && meta != 0 && meta != WILDCARD_META ? (registryId + ":" + meta) : registryId,
                Collections.emptySet(), false);
    }

    public ItemKey(String registryId, int meta, String displayName, Set<String> oreTags) {
        this(registryId, meta, displayName,
                oreTags == null || oreTags.isEmpty()
                        ? Collections.emptySet()
                        : Collections.unmodifiableSet(new LinkedHashSet<>(oreTags)),
                false);
    }

    /** 接收来自 {@link ItemKeyAdapter} 的不可变标签。只有无子类型的耐久物品按型号展示。 */
    ItemKey(String registryId, int meta, String displayName, Set<String> trustedImmutableOreTags, boolean damageOnly) {
        this(registryId, meta, displayName, trustedImmutableOreTags, -1, null, damageOnly);
    }

    private ItemKey(String registryId, int meta, String displayName, Set<String> trustedImmutableOreTags, int uses,
                    List<CarriedCell> carriedCells) {
        this(registryId, meta, displayName, trustedImmutableOreTags, uses, carriedCells, false);
    }

    private ItemKey(String registryId, int meta, String displayName, Set<String> trustedImmutableOreTags, int uses,
                    List<CarriedCell> carriedCells, boolean damageOnly) {
        this.damageOnly = damageOnly;
        this.carriedCells = carriedCells;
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
        return new ItemKey(registryId, meta, displayName, Collections.emptySet(), false);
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
                Collections.emptySet(), false);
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
                || "dreamcraft:clayBucketConcrete".equals(registryId)
                || "IguanaTweaksTConstruct:clayBucketConcrete".equals(registryId);
    }

    public String getFluidName() {
        return kind == KIND_FLUID ? fluidName : null;
    }

    public static ItemKey smelteryFluid(String fluidName, String displayName) {
        String norm = Objects.requireNonNull(fluidName, "fluidName").toLowerCase(Locale.ROOT);
        return new ItemKey(SMELTERY_FLUID_PREFIX + norm, 0,
                displayName != null && !displayName.isEmpty() ? displayName : fluidName,
                Collections.emptySet(), false);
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
