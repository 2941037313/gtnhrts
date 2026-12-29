package com.rtsforeman.legacy.production.recipe;

import java.util.Locale;

/** 缺料追溯的采集终点。锭、碎矿、粉和化工中间体仍需按配方继续拆解。 */
final class RawMaterials {
    private RawMaterials() {}

    static boolean canGather(ItemKey key) {
        if (key == null || key.isSmelteryFluid() || isProcessedOre(key)) return false;
        if (ProductionPlanner.ForwardWavePolicy.isIntrinsicRawBaseCanonicalKey(key.canonicalKey())) return true;
        if (key.isFluid()) return false;
        if (isMinedOre(key)) return true;
        for (String tag : key.oreTags) {
            if ("logWood".equals(tag) || "cobblestone".equals(tag) || "sand".equals(tag)
                    || "gravel".equals(tag) || "treeSapling".equals(tag)) return true;
        }
        return false;
    }

    /** 外部补料的终点。锅炉供汽和野外采集的提示不同，但都不必再找上游配方。 */
    static boolean isSupplyEndpoint(ItemKey key) {
        return canGather(key) || FluidSupply.isSteam(key);
    }

    /** 只标注有明确加工特征的物品，避免把未登记矿辞的原料一概判成半成品。 */
    static boolean isUntracedIntermediate(ItemKey key) {
        if (key == null || isSupplyEndpoint(key)) return false;
        if (ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key) != null || isProcessedOre(key)) return true;
        if (RecipeSelection.isStandardMetalIngotKey(key) || RecipeDirection.isFinishedPart(key)) return true;
        for (String tag : key.oreTags) {
            if (tag == null) continue;
            if (tag.startsWith("cluster") || tag.startsWith("dust") || tag.startsWith("ingot") || tag.startsWith("plate")
                    || tag.startsWith("nugget") || tag.startsWith("wire")) return true;
        }
        String id = key.registryId.toLowerCase(Locale.ROOT);
        return id.endsWith("_cluster") || id.endsWith("_ingot") || id.endsWith("_dust") || id.endsWith("_plate");
    }

    /** GT 的部分磨矿和材料熔化也带有回收标记，保留这些正向加工。 */
    static boolean isRecycling(RecipeStep step) {
        if (!step.isRecycle) return false;
        if (step.kind != RecipeStep.Kind.GT_MACHINE || step.machineId == null) return true;
        boolean grinder = step.machineId.contains("macerator") || step.machineId.contains("hammer")
                || step.machineId.contains("pulverizer");
        if (grinder && onlyOreInputs(step)) return false;
        boolean melting = step.machineId.endsWith("fluidextractor") && step.primaryOutput.isFluid()
                && step.primaryOutput.getFluidName().startsWith("molten.");
        if (!melting && !grinder) return true;
        // 这里仅接受基础形态。工具、零件与不能判明用途的成品不因带有回收标记而放行。
        boolean hasMaterial = false;
        for (IngredientSpec input : step.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.count <= 0) continue;
            if (input.alternatives.isEmpty()) return true;
            for (ItemKey key : input.alternatives) {
                if (key == null || key.isFluid() || key.isSmelteryFluid() || RecipeDirection.isFinishedPart(key)) return true;
                if (!RecipeDirection.isIngot(key) && !key.registryId.equals("minecraft:glass")
                        && key.oreTags.stream().noneMatch(tag -> tag != null && (tag.startsWith("dust")
                        || tag.startsWith("nugget") || tag.startsWith("gem") || tag.equals("blockGlass")))) return true;
                hasMaterial = true;
            }
        }
        return !hasMaterial;
    }

    /** 红石、煤等在原版可直接掉落，整合包也可能需要处理对应的粗矿。 */
    static boolean processesMinedDrop(ItemKey key, RecipeStep step) {
        switch (key.registryId) {
            case "minecraft:redstone":
            case "minecraft:coal":
            case "minecraft:quartz":
            case "minecraft:glowstone_dust":
            case "minecraft:dye":
                return onlyOreInputs(step);
            default:
                return false;
        }
    }

    static boolean onlyOreInputs(RecipeStep step) {
        boolean hasOre = false;
        for (IngredientSpec input : step.inputs) {
            if (input.isProgrammedCircuit || input.nonConsumed || input.count <= 0) continue;
            if (input.alternatives.isEmpty()) return false;
            for (ItemKey alt : input.alternatives) {
                if (alt == null || alt.isFluid() || alt.isSmelteryFluid()
                        || (!isMinedOre(alt) && !isProcessedOre(alt))) return false;
            }
            hasOre = true;
        }
        return hasOre;
    }

    private static boolean isProcessedOre(ItemKey key) {
        for (String tag : key.oreTags) {
            if (tag != null && (tag.startsWith("crushed") || tag.startsWith("dustImpure")
                    || tag.startsWith("dustPure") || tag.startsWith("milled"))) return true;
        }
        String id = key.registryId;
        return id.contains(":crushed_") || id.contains(":purified_") || id.contains(":centrifuged_");
    }

    /** GT 矿石方块还指定了围岩。同样缺料时，粗矿或普通矿石不额外限制采集地点。 */
    static boolean requiresHostRock(ItemKey key) {
        return key != null && key.registryId.startsWith("gregtech:gt.blockores");
    }

    static boolean requiresHostRock(RecipeStep recipe) {
        for (IngredientSpec input : recipe.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.alternatives.isEmpty()) continue;
            if (input.alternatives.stream().allMatch(RawMaterials::requiresHostRock)) return true;
        }
        return false;
    }

    private static boolean isMinedOre(ItemKey key) {
        // GT 的粗矿和碎矿可能共用注册名，必须先看矿辞，不能只看物品名或语言。
        for (String tag : key.oreTags) {
            if (tag != null && (tag.startsWith("rawOre") || tag.startsWith("ore"))) return true;
        }
        String id = key.registryId.toLowerCase(Locale.ROOT);
        String path = id.substring(id.indexOf(':') + 1);
        return path.startsWith("rawore") || path.startsWith("raw_ore_") || path.startsWith("gt.blockores")
                || path.startsWith("ore_") || path.endsWith("_ore")
                || "raw_iron".equals(path) || "raw_gold".equals(path) || "raw_copper".equals(path);
    }
}
