package com.gtnhrts.recipe;

import com.gtnhrts.world.WorldStation;

import java.util.List;
import java.util.Map;

/**
 * 用于查询所有能够产出指定 {@link ItemKey} 的候选配方的抽象接口。
 */
public interface IRecipeSource {
    List<RecipeStep> findRecipesProducing(ItemKey target);

    /** 同一配方索引内可重用通过补料复算的路线提示。 */
    default RefillRoutes refillRoutes() {
        return null;
    }

    /** 假设可以补充采集物，哪些中间件有正向来源？只用于筛选缺料路线，不参与实际扣料。 */
    default ReachabilityMap computeMaterialReachability(Map<ItemKey, Integer> stock, List<WorldStation> stations) {
        return null;
    }

    /**
     * 基于当前库存与工作站集合的可选 O(E) 前向可达性闭包计算。
     * 若不支持则返回 null（例如单元测试中的简易模拟配方源）。
     */
    default ReachabilityMap computeReachability(Map<ItemKey, Integer> initialStock, List<WorldStation> availableStations) {
        return null;
    }
}
