package com.rtsforeman.legacy.compat;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.NasaTier1Layout;
import com.rtsforeman.legacy.production.recipe.RecipeStep;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 只读 GalaxySpace 一级工作台实际使用的注册表；不能用 Galacticraft 默认表或 NEI 显示配方代替。 */
public final class NasaTier1RecipeBridge {
    private static volatile List<RecipeStep> recipes;

    private NasaTier1RecipeBridge() {}

    /** 清空已缓存的一级火箭配方表，供世界重载或注册表刷新后重新按需加载。 */
    public static synchronized void clearCache() {
        recipes = null;
    }

    /** 懒加载并返回当前运行环境中 GalaxySpace 一级火箭 NASA 工作台的全部有效配方。 */
    public static List<RecipeStep> all() {
        List<RecipeStep> ready = recipes;
        if (ready != null) return ready;
        synchronized (NasaTier1RecipeBridge.class) {
            if (recipes == null) recipes = load();
            return recipes;
        }
    }

    /** 收集所有主产物与 {@code target} 匹配的 GalaxySpace 一级火箭工作台配方。 */
    public static void collect(ItemKey target, List<RecipeStep> dest) {
        if (target == null) return;
        for (RecipeStep step : all()) if (step.primaryOutput.matches(target)) dest.add(step);
    }

    private static List<RecipeStep> load() {
        Map<String, RecipeStep> unique = new LinkedHashMap<>();
        try {
            Class<?> registry = Class.forName("galaxyspace.core.recipe.RocketRecipes");
            Class<?> type = Class.forName("micdoodle8.mods.galacticraft.api.recipe.INasaWorkbenchRecipe");
            Method getOutput = type.getMethod("getRecipeOutput");
            Method getInput = type.getMethod("getRecipeInput");
            Object list = registry.getMethod("getRocketT1Recipes").invoke(null);
            if (!(list instanceof List<?>)) return Collections.emptyList();
            for (Object entry : (List<?>) list) {
                if (!type.isInstance(entry)) continue;
                try {
                    Object out = getOutput.invoke(entry);
                    Object in = getInput.invoke(entry);
                    if (!(out instanceof ItemStack) || !(in instanceof Map<?, ?>)) continue;
                    ItemStack stack = (ItemStack) out;
                    if (stack.getItem() == null || stack.stackSize <= 0) continue;
                    Map<Integer, ItemKey> slots = readSlots((Map<?, ?>) in);
                    RecipeStep step = NasaTier1Layout.toStep(ItemKeyAdapter.fromStack(stack), stack.stackSize, slots);
                    if (step != null) unique.putIfAbsent(step.recipeId, step);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    GtnhRtsMod.LOG.warn("Skipping unreadable GalaxySpace T1 NASA workbench recipe", e);
                }
            }
        } catch (ClassNotFoundException absent) {
            // 可选模组未安装；不要生成臆造的替代配方。
        } catch (ReflectiveOperationException | LinkageError | RuntimeException incompatible) {
            GtnhRtsMod.LOG.warn("GalaxySpace T1 NASA workbench registry unavailable", incompatible);
        }
        return Collections.unmodifiableList(new ArrayList<>(unique.values()));
    }

    /** 校验并提取原生 NASA 工作台配方中的 1..21 号物理矩阵槽位映射（严格要求单格数量为 1）。 */
    private static Map<Integer, ItemKey> readSlots(Map<?, ?> raw) {
        Map<Integer, ItemKey> slots = new HashMap<>();
        for (Map.Entry<?, ?> e : raw.entrySet()) {
            if (!(e.getKey() instanceof Integer)) return null;
            Integer slot = (Integer) e.getKey();
            if (slot < 1 || slot > NasaTier1Layout.INPUT_SLOTS) return null;
            if (e.getValue() == null) continue;
            if (!(e.getValue() instanceof ItemStack)) return null;
            ItemStack stack = (ItemStack) e.getValue();
            if (stack.getItem() == null || stack.stackSize != 1) return null;
            ItemKey key = ItemKeyAdapter.fromStack(stack);
            if (key == null) return null;
            slots.put(slot, key);
        }
        return slots;
    }
}