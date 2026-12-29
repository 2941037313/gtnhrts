package com.rtsforeman.legacy.production.recipe;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * 基于当前基础库存与可用工作站计算出的 O(E) 前向可达性闭包（Horn-SAT）结果。
 * 提供 O(1) 瞬时剪枝能力以排除不可达的后期配方（如高级贴片元件 / PBI / 气奥），
 * 并给出最小合成深度指引以防止产生循环（如 短杆 -> 长杆 -> 短杆）。
 */
public final class ReachabilityMap {
    private final Map<String, Integer> exactDepth;
    private final Map<String, Integer> wildcardDepth;
    /** 精确规范键（{@code registryId@meta}）对应的固有正向合成波次（与箱内现有库存无关，0 = 世界原生基础资源）。 */
    private final Map<String, Integer> intrinsicExactDepth;
    /** 物品注册名（忽略损伤值）对应的最小固有正向合成波次，供 {@link ItemKey#WILDCARD_META} 通配模式查询。 */
    private final Map<String, Integer> intrinsicWildcardDepth;

    /** 构建不含预计算固有正向波次表的基础可达性图（兼容旧调用与简易测试桩）。 */
    public ReachabilityMap(Map<String, Integer> exactDepth, Map<String, Integer> wildcardDepth) {
        this(exactDepth, wildcardDepth, null, null);
    }

    /**
     * 构建同时携带当前库存可达深度与无库存固有正向合成波次（FIX-023）的可达性图。
     */
    public ReachabilityMap(Map<String, Integer> exactDepth,
                           Map<String, Integer> wildcardDepth,
                           Map<String, Integer> intrinsicExactDepth,
                           Map<String, Integer> intrinsicWildcardDepth) {
        this.exactDepth = exactDepth == null ? Collections.emptyMap() : new HashMap<>(exactDepth);
        this.wildcardDepth = wildcardDepth == null ? Collections.emptyMap() : new HashMap<>(wildcardDepth);
        this.intrinsicExactDepth = intrinsicExactDepth == null || intrinsicExactDepth.isEmpty()
                ? Collections.emptyMap() : intrinsicExactDepth;
        this.intrinsicWildcardDepth = intrinsicWildcardDepth == null || intrinsicWildcardDepth.isEmpty()
                ? Collections.emptyMap() : intrinsicWildcardDepth;
    }

    public int size() {
        return exactDepth.size();
    }

    /** 判断当前可达性图是否包含预计算的固有正向合成波次表（FIX-023）。 */
    public boolean hasIntrinsicDepth() {
        return !intrinsicExactDepth.isEmpty();
    }

    /**
     * 返回不随箱内零星成品（如 {@code 1x 玻璃} / {@code 1x 书}）漂移的固有正向合成波次（0 = 原生底层资源，>=1 = 最短正向加工步数），
     * 若未收录则返回 -1。用于 O(1) 识别并后置所有反向拆解/回磨/重熔绕路配方（FIX-023）。
     */
    public int getIntrinsicDepth(ItemKey key) {
        if (key == null || intrinsicExactDepth.isEmpty()) return -1;
        if (key.meta == ItemKey.WILDCARD_META) {
            // 通配损伤值优先查注册名最小固有波次，缺失时再回退查显式通配规范键
            Integer w = intrinsicWildcardDepth.get(key.registryId);
            if (w != null) return w;
            Integer ew = intrinsicExactDepth.get(key.registryId + "@" + ItemKey.WILDCARD_META);
            return ew != null ? ew : -1;
        }
        Integer d = intrinsicExactDepth.get(key.canonicalKey());
        return d != null ? d : -1;
    }

    /**
     * 返回配料规格所有替代项中的最小固有正向合成波次；
     * 编程电路不消耗实物，恒视为波次 0；若未启用固有波次表或所有替代项均未收录则返回 -1。
     */
    public int getIntrinsicIngredientDepth(IngredientSpec spec) {
        if (spec == null || spec.isProgrammedCircuit) return 0;
        if (intrinsicExactDepth.isEmpty()) return -1;
        int best = Integer.MAX_VALUE;
        for (ItemKey alt : spec.alternatives) {
            int d = getIntrinsicDepth(alt);
            if (d >= 0 && d < best) {
                best = d;
            }
        }
        return best == Integer.MAX_VALUE ? -1 : best;
    }

    /**
     * 返回最小合成深度（0 = 现有库存直接拥有，>=1 = 可通过合成获得），若不可达则返回 -1。
     *
     * <p>注意：针对具体损伤值（metadata）的查询绝不回退匹配 {@code @32767}；否则一旦拥有白桦原木（{@code log@2}），
     * 就会把橡木原木（{@code log@0}）误判为深度 0 可达，或者把仅持有某一个匠魂模具误判为拥有全部模具。</p>
     */
    public int getDepth(ItemKey key) {
        if (key == null) return -1;
        if (key.meta == ItemKey.WILDCARD_META) {
            Integer w = wildcardDepth.get(key.registryId);
            if (w != null) return w;
            Integer ew = exactDepth.get(key.registryId + "@" + ItemKey.WILDCARD_META);
            return ew != null ? ew : -1;
        }
        Integer d = exactDepth.get(key.canonicalKey());
        return d != null ? d : -1;
    }

    public boolean isReachable(ItemKey key) {
        return getDepth(key) >= 0;
    }

    /**
     * 返回 {@code spec} 所有替代项中的最小可达深度；若全部不可达则返回 -1。
     */
    public int getIngredientDepth(IngredientSpec spec) {
        if (spec == null || spec.isProgrammedCircuit) return 0;
        int best = Integer.MAX_VALUE;
        for (ItemKey alt : spec.alternatives) {
            int d = getDepth(alt);
            if (d >= 0 && d < best) {
                best = d;
            }
        }
        return best == Integer.MAX_VALUE ? -1 : best;
    }

    /**
     * 若 {@code step} 的每一项输入均可达，则返回 {@code 1 + max(各项输入深度)}；只要有任意一项输入不可达则返回 -1。
     */
    public int getRecipeDepth(RecipeStep step) {
        if (step == null) return -1;
        int maxIn = 0;
        for (IngredientSpec in : step.inputs) {
            if (in.isProgrammedCircuit) continue;
            int d = getIngredientDepth(in);
            if (d < 0) return -1;
            if (d > maxIn) maxIn = d;
        }
        return maxIn + 1;
    }
}
