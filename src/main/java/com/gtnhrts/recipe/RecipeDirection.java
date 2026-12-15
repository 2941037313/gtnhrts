package com.gtnhrts.recipe;

import java.util.Locale;

/**
 * 部分拆解也登记成普通组装、熔炼或提取配方。按输入输出的用途识别，不依赖配方列表顺序。
 * 玩家固定的具体配方仍然能选；自动规划不能把设备和容器当耗材。
 */
final class RecipeDirection {
    private RecipeDirection() {}

    enum Source { PRODUCTION, POWDER, CONVERSION }

    /** 同一种金属可能有多个模组的锭，换注册名没有改变原材料。 */
    static boolean repeatsMaterial(ItemKey input, Iterable<ItemKey> ancestors) {
        for (String tag : input.oreTags) {
            // nuggetAnyIron 同时包含铁粒和铸铁粒，不能因此禁止铁粒烧成铸铁粒。
            if (tag == null || tag.contains("Any") || (!tag.startsWith("ingot") && !tag.startsWith("nugget")
                    && !tag.startsWith("dust") && !tag.startsWith("block"))) continue;
            for (ItemKey ancestor : ancestors) {
                if (ancestor.oreTags.contains(tag)) return true;
            }
        }
        return false;
    }

    static boolean dismantlesProduct(RecipeStep step) {
        ItemKey output = step.primaryOutput;
        boolean circuit = isCircuit(output);
        boolean remelt = isRemelting(step) && (isIngot(output) || isMolten(output) || hasPrefix(output, "nugget"));
        if (!circuit && !remelt) return false;
        boolean consumed = false;
        for (IngredientSpec input : step.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.count <= 0) continue;
            if (input.alternatives.isEmpty()) return false;
            for (ItemKey key : input.alternatives) {
                if (key == null) return false;
                if (circuit ? !isConfiguredDevice(key) : !isFinishedPart(key)) return false;
            }
            consumed = true;
        }
        return consumed;
    }

    /** 缺少输入时，不能先压出存储块，再拆成散料或熔融液。现有存储块仍可正常使用。 */
    static boolean unpacksStorage(RecipeStep step) {
        if (step.kind != RecipeStep.Kind.TIC_SMELTERY_MELT && !step.isMachineRecipe()) return false;
        IngredientSpec only = null;
        for (IngredientSpec spec : step.inputs) {
            if (spec.nonConsumed || spec.isProgrammedCircuit || spec.count <= 0) continue;
            if (only != null) return false;
            only = spec;
        }
        if (only == null || only.alternatives.isEmpty()) return false;
        if (!isIngot(step.primaryOutput) && !isMolten(step.primaryOutput)
                && !hasPrefix(step.primaryOutput, "dust") && !hasPrefix(step.primaryOutput, "gem")
                && !hasPrefix(step.primaryOutput, "nugget") && !step.machineId.endsWith("unpackager")) return false;
        for (ItemKey key : only.alternatives) {
            if (key == null || key.isFluid() || key.isSmelteryFluid()) return false;
            String id = key.registryId.toLowerCase(Locale.ROOT);
            if (!id.contains("compressed") && !id.contains("blockmetal") && !id.endsWith("_block")
                    && !id.contains(":block_") && !hasPrefix(key, "block")) return false;
        }
        return true;
    }

    /** 熔化、浇铸和拆单元只改变材料的形式，原料未知时优先寻找真正制造该材料的工序。 */
    private static boolean changesForm(RecipeStep step) {
        if (step.kind == RecipeStep.Kind.TIC_CASTING_TABLE || step.kind == RecipeStep.Kind.TIC_CASTING_BASIN) {
            return isIngot(step.primaryOutput);
        }
        if (step.kind == RecipeStep.Kind.TIC_SMELTERY_MELT) return true;
        if (step.primaryOutput.isFluid()) {
            return step.machineId.endsWith("canner") || (isMolten(step.primaryOutput)
                    && step.machineId.contains("fluidextractor"));
        }
        if (hasPrefix(step.primaryOutput, "dust") && !hasPrefix(step.primaryOutput, "dustTiny")
                && !hasPrefix(step.primaryOutput, "dustSmall")) {
            return step.inputs.stream().filter(input -> !input.nonConsumed)
                    .anyMatch(input -> input.alternatives.stream().anyMatch(key ->
                            hasPrefix(key, "dustTiny") || hasPrefix(key, "dustSmall")));
        }
        if (hasPrefix(step.primaryOutput, "stick") && !hasPrefix(step.primaryOutput, "stickLong")) {
            return step.inputs.stream().filter(input -> !input.nonConsumed)
                    .anyMatch(input -> input.alternatives.stream().anyMatch(key -> hasPrefix(key, "stickLong")));
        }
        if (!isIngot(step.primaryOutput)) return false;
        return step.machineId.contains("fluidsolidifier") || step.machineId.contains("extruder")
                || step.machineId.contains("alloysmelter") && step.inputs.stream()
                    .anyMatch(spec -> spec.alternatives.stream().anyMatch(key -> hasPrefix(key, "nugget")));
    }

    /** 例如电解水只需要水和空单元。空仓时不应先尝试拆解复杂化合物来制取氧气。 */
    static boolean usesNaturalFluid(RecipeStep step) {
        if (!step.primaryOutput.isFluid()) return false;
        boolean hasFluid = false;
        for (IngredientSpec spec : step.inputs) {
            if (spec.nonConsumed || spec.isProgrammedCircuit || spec.count <= 0) continue;
            for (ItemKey input : spec.alternatives) {
                if (input == null) return false;
                if (input.isFluid() && RawMaterials.canGather(input)) hasFluid = true;
                else if (!input.oreTags.contains("cellEmpty")) return false;
            }
        }
        return hasFluid;
    }

    /** 合金和炼钢应优先用基础金属，不应要求先提供相同金属的另一种形态。 */
    static Source source(RecipeStep step) {
        if (changesForm(step)) return Source.CONVERSION;
        if (!step.machineId.contains("blastfurnace") || !isIngot(step.primaryOutput)) return Source.PRODUCTION;
        for (IngredientSpec input : step.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.alternatives.isEmpty()) continue;
            ItemKey first = input.alternatives.get(0);
            if (first == null || first.isFluid()) continue;
            if (isIngot(first)) return Source.PRODUCTION;
            if (hasPrefix(first, "dust")) return Source.POWDER;
        }
        return Source.PRODUCTION;
    }

    private static boolean hasPrefix(ItemKey key, String prefix) {
        return key != null && key.oreTags.stream().anyMatch(tag -> tag != null && tag.startsWith(prefix));
    }

    static boolean isIngot(ItemKey item) {
        return item.registryId.endsWith("_ingot") || hasPrefix(item, "ingot");
    }

    private static boolean isCircuit(ItemKey item) {
        return item.registryId.equals("IC2:itemPartCircuit") || item.registryId.equals("IC2:itemPartCircuitAdv")
                || hasPrefix(item, "circuit");
    }

    private static boolean isConfiguredDevice(ItemKey item) {
        String id = item.registryId.toLowerCase(Locale.ROOT);
        return id.endsWith("card") || id.contains(":card_") || id.endsWith(":cardappeng")
                || id.endsWith("integrated_circuit") || id.endsWith("programmed_circuit");
    }

    private static boolean isMolten(ItemKey item) {
        return item.isSmelteryFluid() || (item.isFluid() && item.getFluidName().startsWith("molten."));
    }

    private static boolean isRemelting(RecipeStep step) {
        return step.kind == RecipeStep.Kind.SMELTING || step.kind == RecipeStep.Kind.TIC_SMELTERY_MELT
                || step.machineId.contains("fluidextractor") || step.machineId.contains("alloysmelter")
                || step.machineId.contains("arcfurnace");
    }

    private static final String[] COMPONENT_TAGS = {
            "plate", "gear", "screw", "rotor", "bolt", "foil", "pipe", "cable", "wire", "bars",
            "ring", "round", "spring", "stick", "toolHead", "turbineBlade", "sheetmetal", "frameGt"
    };

    static boolean isFinishedPart(ItemKey key) {
        if (key.isFluid() || key.isSmelteryFluid() || RawMaterials.canGather(key)) return false;
        String id = key.registryId.toLowerCase(Locale.ROOT);
        // GT5 复用同一注册名，部分硬币、矿车轮、燃料罐、电池外壳和太阳能覆盖板没有矿辞。
        if (id.equals("gregtech:gt.metaitem.01")) {
            switch (key.meta) {
                case 32001: case 32008: case 32009: case 32010:
                case 32100: case 32101:
                case 32400: case 32401: case 32500: case 32750:
                    return true;
            }
        }
        if (id.startsWith("tgregworks:tgregtoolpart") || id.startsWith("tconstruct:toolpart")) return true;
        if (id.endsWith("fuelcan") || id.endsWith("fuel_can") || id.contains("minecart")
                || id.endsWith("wheel") || id.endsWith("bucket") || id.contains("tool.")
                || id.contains("metatool") || id.endsWith("bars") || id.endsWith("grate")
                || id.endsWith("blockfencemetal") || id.endsWith("tincan") || id.endsWith("canempty")
                || isConfiguredDevice(key)) return true;
        for (String tag : key.oreTags) {
            if (tag == null) continue;
            for (String prefix : COMPONENT_TAGS) if (tag.startsWith(prefix)) return true;
        }
        return false;
    }
}
