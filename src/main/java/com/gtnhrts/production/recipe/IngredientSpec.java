package com.gtnhrts.production.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 配方的单项输入需求（可接受多个 OreDict 矿辞替代项，也可以是不消耗的工具/模具）。
 */
public final class IngredientSpec {
    public static final int INDEXED_LOOKUP_THRESHOLD = 4;

    public final List<ItemKey> alternatives;
    public final int count;
    /** GT basis points per batch. A chance of zero still requires the ingredient to start. */
    public final int consumptionChance;

    public IngredientSpec withConsumptionChance(int chance) {
        if (chance < 0 || chance > 10000) chance = 10000;
        return chance == consumptionChance ? this : new IngredientSpec(alternatives, count, nonConsumed,
                isProgrammedCircuit, circuitNumber, label, chance);
    }

    int plannedAmount(int batches, int available, boolean bounded) {
        int full = Math.multiplyExact(count, batches);
        if (!bounded || nonConsumed || consumptionChance >= 10000 || batches <= 1 || count == 0) return full;
        if (consumptionChance == 0) return count;
        // One complete batch must be present. Use existing reserves up to worst case, then
        // provision expected consumption if the normal completely backed route failed.
        int provision = 1 + (int) (((long) (batches - 1) * consumptionChance + 9999) / 10000);
        return count * Math.min(batches, Math.max(provision, Math.max(0, available) / count));
    }
    public final boolean nonConsumed;
    public final boolean isProgrammedCircuit;
    public final int circuitNumber;
    public final String label;

    private final Set<String> circuitOres;
    private final boolean variantInput;
    private final Set<String> indexedRegistryIds;
    private final Set<ItemKey> exactAlternatives;
    private final Set<String> wildcardRegistryIds;

    public IngredientSpec(List<ItemKey> alternatives, int count, boolean nonConsumed,
                          boolean isProgrammedCircuit, int circuitNumber, String label) {
        this(alternatives, count, nonConsumed, isProgrammedCircuit, circuitNumber, label, 10000);
    }

    private IngredientSpec(List<ItemKey> alternatives, int count, boolean nonConsumed,
                           boolean isProgrammedCircuit, int circuitNumber, String label, int chance) {
        this.consumptionChance = chance;
        this.alternatives = alternatives == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(alternatives));
        this.count = Math.max(0, count);
        this.nonConsumed = nonConsumed;
        this.isProgrammedCircuit = isProgrammedCircuit;
        this.circuitNumber = circuitNumber;
        this.label = (label != null && !label.isEmpty())
                ? label
                : (this.alternatives.isEmpty() || this.alternatives.get(0) == null ? "?" : this.alternatives.get(0).displayName);

        Set<String> ores = null;
        boolean variants = false;
        if (!nonConsumed && !isProgrammedCircuit) {
            for (ItemKey alt : this.alternatives) {
                if (alt != null && alt.hasVariantWildcard()) variants = true;
                String ore = CircuitIngredient.ore(alt);
                if (ore == null) continue;
                if (ores == null) ores = new HashSet<>();
                ores.add(ore);
            }
        }
        circuitOres = ores == null ? Collections.emptySet() : ores;
        variantInput = variants;

        if (this.alternatives.size() >= INDEXED_LOOKUP_THRESHOLD) {
            int cap = Math.max(8, (int) (this.alternatives.size() / 0.75f) + 1);
            Set<String> regIds = new HashSet<>();
            Set<ItemKey> exactSet = new HashSet<>(cap);
            Set<String> wildcardRegs = null;
            for (ItemKey alt : this.alternatives) {
                if (alt == null) continue;
                regIds.add(alt.registryId);
                exactSet.add(alt);
                if (alt.meta == ItemKey.WILDCARD_META) {
                    if (wildcardRegs == null) {
                        wildcardRegs = new HashSet<>();
                    }
                    wildcardRegs.add(alt.registryId);
                }
            }
            this.indexedRegistryIds = regIds;
            this.exactAlternatives = exactSet;
            this.wildcardRegistryIds = wildcardRegs != null ? wildcardRegs : Collections.emptySet();
        } else {
            this.indexedRegistryIds = null;
            this.exactAlternatives = null;
            this.wildcardRegistryIds = null;
        }
    }

    /** Only prefer iron when the same ore-dictionary form also accepts another iron grade. */
    public ItemKey plainIronAlternative() {
        if (nonConsumed || isProgrammedCircuit || alternatives.size() < 2) return null;
        for (ItemKey other : alternatives) {
            if (other == null) continue;
            for (String tag : other.oreTags) {
                if (tag == null) continue;
                String grade = tag.endsWith("CastIron") ? "CastIron" : tag.endsWith("WroughtIron")
                        ? "WroughtIron" : tag.endsWith("PigIron") ? "PigIron" : null;
                if (grade == null) continue;
                String plain = tag.substring(0, tag.length() - grade.length()) + "Iron";
                for (ItemKey candidate : alternatives) {
                    if (candidate != null && !candidate.equals(other) && candidate.meta != ItemKey.WILDCARD_META
                            && candidate.oreTags.contains(plain)) return preferredPlate(candidate);
                }
            }
        }
        return null;
    }

    /** Keep the ore-dictionary choice open. A plate from a different metal is never a display alias. */
    public ItemKey displayAlternative() {
        if (alternatives.isEmpty()) return null;
        ItemKey iron = plainIronAlternative();
        if (iron != null) return iron;
        for (ItemKey item : alternatives)
            if (item != null && !CircuitIngredient.generic(item)) return preferredPlate(item);
        return alternatives.get(0);
    }

    public boolean acceptsCircuitStock() { return !circuitOres.isEmpty(); }

    /** Expand only the input, never ItemKey.matches or the requested output. */
    public List<ItemKey> stockAlternatives(Iterable<ItemKey> stock) {
        if (!acceptsCircuitStock() && !variantInput) return alternatives;
        var items = new java.util.LinkedHashSet<>(alternatives);
        if (variantInput) items.removeIf(item -> item != null && item.hasVariantWildcard());
        for (ItemKey item : stock) if (accepts(item)) items.add(item);
        return new ArrayList<>(items);
    }

    private boolean matchesCircuit(ItemKey item) {
        if (item == null || item.meta == ItemKey.WILDCARD_META || CircuitIngredient.generic(item)) return false;
        for (String tag : circuitOres) if (item.oreTags.contains(tag)) return true;
        return false;
    }

    public ItemKey preferredStock(java.util.Map<ItemKey, Integer> stock, ItemKey fallback) {
        if (fallback == null || stock.isEmpty() || isProgrammedCircuit || alternatives.isEmpty() || !acceptsCircuitStock()
                && alternatives.size() == 1 && !alternatives.get(0).hasVariantWildcard()) return fallback;
        ItemKey best = fallback;
        int largest = stock.getOrDefault(fallback, 0);
        for (var entry : stock.entrySet()) {
            if (entry.getValue() > largest && accepts(entry.getKey()) && !entry.getKey().hasVariantWildcard()) {
                best = entry.getKey();
                largest = entry.getValue();
            }
        }
        return best;
    }

    static boolean specificPlate(String tag) {
        return tag != null && tag.startsWith("plate") && tag.length() > 5 && !tag.startsWith("plateAny");
    }

    private ItemKey preferredPlate(ItemKey first) {
        if (first == null || nonConsumed || isProgrammedCircuit || alternatives.size() == 1
                || first.registryId.startsWith("gregtech:")) return first;
        for (String tag : first.oreTags) {
            if (!specificPlate(tag)) continue;
            for (ItemKey other : alternatives) {
                if (other != null && other.registryId.startsWith("gregtech:") && other.meta != ItemKey.WILDCARD_META
                        && other.oreTags.contains(tag)) return other;
            }
        }
        return first;
    }

    public static IngredientSpec consumed(ItemKey key, int count) {
        return new IngredientSpec(Collections.singletonList(key), count, false, false, -1, key.displayName);
    }

    public static IngredientSpec consumedAny(List<ItemKey> alternatives, int count, String label) {
        return new IngredientSpec(alternatives, count, false, false, -1, label);
    }

    public static IngredientSpec tool(List<ItemKey> toolAlternatives, String label) {
        return new IngredientSpec(toolAlternatives, 1, true, false, -1, label);
    }

    public static IngredientSpec nonConsumedCatalyst(ItemKey catalyst) {
        return new IngredientSpec(Collections.singletonList(catalyst), 1, true, false, -1, catalyst.displayName);
    }

    public static IngredientSpec circuit(int configNumber) {
        return new IngredientSpec(Collections.emptyList(), 0, true, true, configNumber, "Circuit #" + configNumber);
    }

    /** 当该配料启用 O(1) 哈希索引查找（{@code alternatives.size() >= 4}）时返回 true。 */
    public boolean isIndexedLookup() {
        return indexedRegistryIds != null;
    }

    public boolean accepts(ItemKey candidate) {
        if (candidate == null) return false;
        if (acceptsCircuitStock() && matchesCircuit(candidate)) return true;
        if (indexedRegistryIds != null) {
            if (candidate.meta == ItemKey.WILDCARD_META && indexedRegistryIds.contains(candidate.registryId)
                    || exactAlternatives.contains(candidate) || wildcardRegistryIds.contains(candidate.registryId)) {
                return true;
            }
            // 带部件签名的匠魂工具也能用于要求裸工具的配方，和 ItemKey.matches 保持一致。
            int signature = candidate.registryId.indexOf("#tic=");
            if (signature <= 0) return false;
            String bare = candidate.registryId.substring(0, signature);
            return wildcardRegistryIds.contains(bare) || exactAlternatives.contains(ItemKey.of(bare, 0));
        }
        for (ItemKey alt : alternatives) {
            if (candidate.matches(alt)) {
                return true;
            }
        }
        return false;
    }

    /** 先分配只能使用指定材料的槽，再让可替换槽从剩余库存挑选。有序配方的格子坐标保持原样。 */
    public int allocationPriority() {
        if (nonConsumed) return 0;
        if (acceptsCircuitStock()) return Integer.MAX_VALUE;
        if (alternatives.size() == 1 && alternatives.get(0) != null
                && alternatives.get(0).meta == ItemKey.WILDCARD_META) return Integer.MAX_VALUE;
        return alternatives.size();
    }

    public boolean hasMaterialChoice() {
        return !nonConsumed && (alternatives.size() > 1 || allocationPriority() == Integer.MAX_VALUE);
    }

    public static List<IngredientSpec> allocationOrder(List<IngredientSpec> inputs) {
        for (int i = 1; i < inputs.size(); i++) {
            if (inputs.get(i).allocationPriority() < inputs.get(i - 1).allocationPriority()) {
                List<IngredientSpec> sorted = new ArrayList<>(inputs);
                sorted.sort(java.util.Comparator.comparingInt(IngredientSpec::allocationPriority));
                return sorted;
            }
        }
        return inputs;
    }

    @Override
    public String toString() {
        if (isProgrammedCircuit) return "Circuit #" + circuitNumber;
        return (nonConsumed ? "[Tool/Catalyst] " : count + "x ") + label + (consumptionChance < 10000 ? " (" + consumptionChance / 100.0 + "%)" : "");
    }
}
