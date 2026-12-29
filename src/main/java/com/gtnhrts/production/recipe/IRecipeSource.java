package com.gtnhrts.production.recipe;

import com.gtnhrts.world.WorldStation;

import java.util.List;
import java.util.Map;

/**
 * 用于查询所有能够产出指定 {@link ItemKey} 的候选配方的抽象接口。
 */
public interface IRecipeSource {
    List<RecipeStep> findRecipesProducing(ItemKey target);

    default DisabledRecipes disabledRecipes() { return DisabledRecipes.EMPTY; }

    /** Nonblocking. Null while warming or when the source only supports point lookups. */
    default RecipeCostGraph costGraph(List<WorldStation> stations) { return null; }

    /** 自动规划、缺料诊断和补料重放共用同一个候选范围。 */
    default List<RecipeStep> enabledProductionRecipes(ItemKey item) {
        return disabledRecipes().enabled(RecipeDirection.productionRecipes(findRecipesProducing(item)));
    }

    /** 仅在没有可用候选时查询，避免把只能拆解得到的中间件误报成原料。 */
    default boolean hasOnlyRecoveryRecipes(ItemKey target) {
        List<RecipeStep> recipes = findRecipesProducing(target);
        return recipes != null && !recipes.isEmpty() && RecipeDirection.productionRecipes(recipes).isEmpty();
    }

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
