package com.gtnhrts.production.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * 部分拆解也登记成普通组装、熔炼或提取配方。按输入输出的用途识别，不依赖配方列表顺序。
 * 只影响 RTS 的候选，不改动游戏注册的配方。
 */
final class RecipeDirection {
    private RecipeDirection() {}

    enum Source { PRODUCTION, POWDER, CONVERSION }

    /** GTNR 会反转组装和工作台配方，生成的拆解配方不一定带 RECYCLE 标记。 */
    static boolean isRecoveryMap(String id) {
        return "gtnr.recipe.disassembler".equalsIgnoreCase(id)
                || "gt.recipe.disassembler".equalsIgnoreCase(id)
                || "ic.recipe.recycler".equalsIgnoreCase(id)
                || "ic2.recycler".equalsIgnoreCase(id) // GT 回收机的 NEI 页面
                || "otht.recipe.RCY".equalsIgnoreCase(id)
                || "gt.recipe.recycler".equalsIgnoreCase(id);
    }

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

    /**
     * 在排序和读取旧钉选之前统一过滤回收。返回原列表时不做复制，也不会改动配方源。
     * 同一矿辞槽有正常原料和成品两类选项时，只移除会被拆掉的成品。
     */
    static List<RecipeStep> productionRecipes(List<RecipeStep> recipes) {
        if (recipes == null || recipes.isEmpty()) return Collections.emptyList();
        List<RecipeStep> kept = null;
        for (int i = 0; i < recipes.size(); i++) {
            RecipeStep original = recipes.get(i);
            RecipeStep step = productionRecipe(original);
            List<RecipeStep> variants = step == null ? null : SingleUseTools.split(step);
            if (kept == null && (step == null || step != original || variants != null))
                kept = new ArrayList<>(recipes.subList(0, i));
            if (variants != null) kept.addAll(variants);
            else if (kept != null && step != null) kept.add(step);
        }
        return kept == null ? recipes : kept;
    }

    /** Extra automatic-only restrictions. The catalogue and explicit recipe pins keep their original choices. */
    static boolean automatic(RecipeStep step) {
        if (step.isProductionLineRecipe()) return true;
        if (CircuitIngredient.generic(step.primaryOutput)) return false;
        boolean material = isBulkMaterial(step.primaryOutput) || hasPrefix(step.primaryOutput, "plate")
                || step.primaryOutput.registryId.endsWith("_plate");
        boolean circuit = isCircuit(step.primaryOutput) || step.machineId.endsWith("formingpress");
        if (!material && !circuit) return true;
        int inputs = 0;
        boolean generic = false;
        for (var input : step.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.count <= 0) continue;
            inputs++;
            if (input.alternatives.isEmpty()) continue;
            if (circuit && input.alternatives.stream().allMatch(CircuitIngredient::generic)) generic = true;
            if (material && input.alternatives.stream().anyMatch(RecipeDirection::device)) return false;
        }
        return !generic || inputs > 1;
    }

    private static boolean device(ItemKey key) {
        if (key == null || key.isFluid() || key.isSmelteryFluid()) return false;
        String id = key.registryId.toLowerCase(Locale.ROOT);
        return id.equals("gregtech:gt.blockmachines") || id.startsWith("gregtech:gt.blockcasings")
                || id.equals("ic2:blockmachine") || id.endsWith("_machine") || id.endsWith("_hull")
                || id.endsWith("_casing") || id.endsWith("_chassis") || id.endsWith("_tool")
                || hasPrefix(key, "machineHull") || hasPrefix(key, "machineCasing")
                || hasPrefix(key, "craftingTool") || RecipeSelection.isProtectedReusableMoldShapeOrTool(key);
    }

    static RecipeStep productionRecipe(RecipeStep step) {
        if (step == null || isRecoveryMap(step.machineId) || RawMaterials.isRecycling(step)
                || !FluidSupply.isSource(step)) return null;
        boolean destructive = RecipeSelection.isDestructiveRemeltOrCrushStep(step);
        boolean recovery = (destructive || isRemelting(step)) && isBulkMaterial(step.primaryOutput);
        boolean circuit = isCircuit(step.primaryOutput) && step.inputs.stream()
                .filter(input -> !input.nonConsumed && !input.isProgrammedCircuit && input.count > 0)
                .limit(2).count() == 1;
        // IC2 的基础机器外壳可在工作台直接拆回铁锭，配方没有 RECYCLE 标记。
        boolean unpackMachine = step.isCraftingRecipe() && isIngot(step.primaryOutput) && step.primaryOutputCount > 1;
        if (!recovery && !destructive && !circuit && !unpackMachine) return step;

        Predicate<ItemKey> rejected = key -> {
            if (key == null || key.isFluid() || key.isSmelteryFluid()) return false;
            if (destructive && RecipeSelection.isProtectedReusableMoldShapeOrTool(key)) return true;
            if (circuit && isConfiguredDevice(key)) return true;
            if (unpackMachine && ("IC2:blockMachine".equalsIgnoreCase(key.registryId)
                    || "gregtech:gt.blockmachines".equalsIgnoreCase(key.registryId))) return true;
            return recovery && isManufacturedInput(key);
        };
        List<IngredientSpec> inputs = withoutRecoveryInputs(step.inputs, rejected);
        if (inputs == null) return null;
        if (inputs == step.inputs) return step;
        List<IngredientSpec> grid = withoutRecoveryInputs(step.craftingGrid, rejected);
        return grid == null ? null : step.withPinnedInputs(inputs, grid);
    }

    private static List<IngredientSpec> withoutRecoveryInputs(List<IngredientSpec> specs, Predicate<ItemKey> rejected) {
        List<IngredientSpec> result = null;
        for (int i = 0; i < specs.size(); i++) {
            IngredientSpec input = specs.get(i);
            if (input == null || input.nonConsumed || input.isProgrammedCircuit || input.count <= 0) continue;
            if (input.alternatives.stream().noneMatch(rejected)) continue;
            List<ItemKey> allowed = new ArrayList<>(input.alternatives);
            allowed.removeIf(rejected);
            if (allowed.isEmpty()) return null;
            if (result == null) result = new ArrayList<>(specs);
            result.set(i, IngredientSpec.consumedAny(allowed, input.count, input.label)
                    .withConsumptionChance(input.consumptionChance));
        }
        return result == null ? specs : result;
    }

    private static boolean isBulkMaterial(ItemKey item) {
        return isIngot(item) || isMolten(item) || hasPrefix(item, "nugget") || hasPrefix(item, "dust")
                || hasPrefix(item, "gem") || item.registryId.endsWith("_dust") || item.registryId.endsWith("_nugget");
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
        if (ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(step.primaryOutput) == null) return false;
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
            "ring", "round", "spring", "stick", "toolHead", "turbineBlade", "sheetmetal", "frameGt", "itemCasing"
    };

    /**
     * 2.9.0 有少数成品没有材料矿辞。仅在粉碎、重熔等工序产出基础材料时使用这个判断。
     * 注册名和元数据与语言无关，不按名称中是否出现“矿”“铁”等字样猜测。
     */
    private static boolean isManufacturedInput(ItemKey key) {
        if (isFinishedPart(key)) return true;
        String id = key.registryId.toLowerCase(Locale.ROOT);
        switch (id) {
            case "gregtech:gt.metaitem.02":
                return (key.meta >= 32470 && key.meta <= 32499) || key.meta == 32587; // 木板覆盖板
            case "bartworks:biolabmodules":
            case "forestry:engine":
            case "forestry:grafter":
            case "draconicevolution:dislocatorinhibitor":
            case "dreamcraft:tier2booster":
            case "dreamcraft:tier3booster":
            case "dreamcraft:tier4booster":
            case "minecraft:tripwire_hook":
            case "minecraft:golden_carrot":
            case "minecraft:speckled_melon":
            case "minecraft:beacon":
            case "minecraft:enchanting_table":
            case "minecraft:jukebox":
            case "minecraft:crafting_table":
            case "minecraft:bookshelf":
            case "minecraft:lever":
            case "minecraft:furnace":
            case "minecraft:lit_furnace":
            case "etfuturum:smoker":
            case "ic2:blockcrop":
            case "thaumichorizons:goldegg":
                return true;
            default:
                return id.startsWith("catwalks:catwalk_") || id.startsWith("catwalks:cagedladder_")
                        || id.equals("catwalks:support_column") || id.endsWith("_boat")
                        || id.endsWith(":boat") || id.endsWith("_raft") || id.endsWith("_button")
                        || id.endsWith("_pressure_plate") || id.startsWith("etfuturum:pressure_plate_");
        }
    }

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
        if (id.startsWith("tgregworks:tgregtoolpart") || id.startsWith("tconstruct:toolpart")
                || id.equals("gregtech:gt.blockmachines") || id.startsWith("gregtech:gt.blockcasings")
                || id.startsWith("gregtech:gt.blockframes")) return true;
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
