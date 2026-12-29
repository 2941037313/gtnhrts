package com.rtsforeman.legacy.production.recipe;

import java.util.ArrayList;
import java.util.List;

/** 只判断当前所求的流体。为了其他目标运行同一配方时，仍按实际产物入账。 */
final class FluidSupply {
    private FluidSupply() {}

    static boolean isSteam(ItemKey key) {
        return key != null && isSteam(key.getFluidName());
    }

    static boolean isSteamKey(String key) {
        return "fluid:steam@0".equals(key) || "fluid:ic2steam@0".equals(key);
    }

    private static boolean isSteam(String name) {
        // 不合并两种蒸汽，也不匹配蒸汽裂化燃料等名称相近的流体。
        return "steam".equals(name) || "ic2steam".equals(name);
    }

    /** GT 的物品和流体槽分别编号，流体槽 0 也可能只是做硝石、炼钨时的副产蒸汽。 */
    static boolean canSupply(String name, String machineId) {
        return !isSteam(name) || "gt.recipe.thermalboiler".equals(machineId)
                || "gt.recipe.fluidheater".equals(machineId) || isExtraction(machineId);
    }

    static boolean isSource(RecipeStep step) {
        ItemKey output = step.primaryOutput;
        if (!output.isFluid()) return !returnsEmptyCell(step);
        if (!step.isProductionLineRecipe() && isSteam(output)) {
            if (!canSupply(output.getFluidName(), step.machineId)) return false;
            if ("gt.recipe.fluidheater".equals(step.machineId) && !heatsWater(step)) return false;
        }

        // 灌装、洗涤等工序可能返还投入的原液。只减去每种选法都必扣的量，保留可替换输入及净增产。
        long consumed = 0;
        for (IngredientSpec input : step.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.count <= 0 || input.alternatives.isEmpty()) continue;
            if (input.alternatives.stream().allMatch(output::equals)) consumed += input.count;
        }
        return consumed < step.primaryOutputCount;
    }

    // 部分装粉的 GT 单元不带流体 NBT。排空它们只会归还容器，不能用来生产空单元。
    private static boolean returnsEmptyCell(RecipeStep step) {
        if (!step.primaryOutput.oreTags.contains("cellEmpty")) return false;
        for (IngredientSpec input : step.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.count <= 0 || input.alternatives.isEmpty()) continue;
            if (input.alternatives.stream().allMatch(FluidSupply::isFilledCell)) return true;
        }
        return false;
    }

    private static boolean isFilledCell(ItemKey key) {
        if (key == null || key.isFluid() || key.isSmelteryFluid() || key.oreTags.contains("cellEmpty")) return false;
        return ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key) != null
                || key.oreTags.stream().anyMatch(tag -> tag != null && tag.startsWith("cell")
                        && tag.length() > 4 && Character.isUpperCase(tag.charAt(4)));
    }

    /** 自动规划不能为了普通水消耗酸液、酒或化工中间体，手选仍可用这些配方。 */
    static List<RecipeStep> automaticSources(ItemKey target, List<RecipeStep> recipes) {
        if (!"water".equals(target.getFluidName()) || recipes.isEmpty()) return recipes;
        List<RecipeStep> result = new ArrayList<>();
        for (RecipeStep recipe : recipes) {
            if (recipe.isProductionLineRecipe() || recipe.kind == RecipeStep.Kind.WATER_FILL
                    || isExtraction(recipe.machineId) || recipe.inputs.isEmpty()) {
                result.add(recipe);
            }
        }
        return result;
    }

    /** 缺料排序优先考虑制气、原油脱硫和一次裂化。已有中间体时仍可直接加工。 */
    static boolean hasDirectFeed(RecipeStep step) {
        String output = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(step.primaryOutput);
        if (output == null) return false;
        if (RecipeDirection.usesNaturalFluid(step)) return true;
        // 乙烯等可以直接蒸馏裂化石脑油。不能反过来为生产石脑油去裂化轻燃油。
        if ("gt.recipe.distillery".equals(step.machineId) || "gt.recipe.distillationtower".equals(step.machineId)) {
            if ("liquid_light_fuel".equals(output) || "liquid_heavy_fuel".equals(output)
                    || "liquid_naphtha".equals(output) || "gas_gas".equals(output)) return false;
            for (IngredientSpec input : step.inputs) {
                if (input.nonConsumed || input.isProgrammedCircuit || input.count <= 0) continue;
                for (ItemKey key : input.alternatives) {
                    String name = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key);
                    if (name != null && (name.endsWith("cracked.naphtha") || name.endsWith("cracked.lightfuel")
                            || name.endsWith("cracked.heavyfuel") || name.endsWith("cracked.gas"))) return true;
                }
            }
            return false;
        }
        // GTNH 2.9.0 的含硫轻燃油注册名拼作 sufluric。
        boolean hydrogen = false;
        boolean oil = false;
        for (IngredientSpec input : step.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.count <= 0) continue;
            for (ItemKey key : input.alternatives) {
                String name = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key);
                if ("hydrogen".equals(name)) hydrogen = true;
                if ("liquid_sufluriclight_fuel".equals(name) || "liquid_sulfuricheavy_fuel".equals(name)
                        || "liquid_sulfuricnaphtha".equals(name) || "gas_sulfuricgas".equals(name)
                        || "gas_natural_gas".equals(name)) oil = true;
            }
        }
        return hydrogen && oil;
    }

    /** 压缩空气只需要空单元。有压缩机时继续查空单元，缺机器时才直接提示补充空气。 */
    static boolean compressesAir(RecipeStep step) {
        if (!"air".equals(step.primaryOutput.getFluidName()) || !"gt.recipe.compressor".equals(step.machineId)) return false;
        for (IngredientSpec input : step.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.count <= 0) continue;
            if (input.alternatives.isEmpty() || input.alternatives.stream().anyMatch(k -> !k.oreTags.contains("cellEmpty"))) {
                return false;
            }
        }
        return true;
    }

    private static boolean heatsWater(RecipeStep step) {
        boolean water = false;
        for (IngredientSpec input : step.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.count <= 0) continue;
            for (ItemKey key : input.alternatives) {
                String fluid = key.getFluidName();
                if (!"water".equals(fluid) && !"ic2distilledwater".equals(fluid) && !"distilledwater".equals(fluid)) return false;
                water = true;
            }
        }
        return water;
    }

    private static boolean isExtraction(String machineId) {
        return "gt.recipe.fluidextractor".equals(machineId) || "gt.recipe.canner".equals(machineId)
                || "gt.recipe.fluidcanner".equals(machineId);
    }

    static boolean needsStockedContainer(RecipeStep step) {
        return isSteam(step.primaryOutput) && !step.isProductionLineRecipe()
                && isExtraction(step.machineId);
    }
}
