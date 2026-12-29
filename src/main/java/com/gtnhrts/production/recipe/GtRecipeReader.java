package com.gtnhrts.production.recipe;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.production.recipe.InGameRecipeSource.ContainerCanningFilterPolicy;
import com.gtnhrts.production.recipe.InGameRecipeSource.IndexedGtRecipe;
import com.gtnhrts.production.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy;
import com.gtnhrts.production.recipe.ItemKeyAdapter.ItemMetaKey;
import com.gtnhrts.world.GtMachineInspector;
import cpw.mods.fml.common.registry.GameData;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.objects.ItemData;
import gregtech.api.recipe.RecipeMap;
import gregtech.api.util.GTOreDictUnificator;
import gregtech.api.util.GTRecipe;
import gregtech.api.util.GTRecipeConstants;
import net.minecraft.item.Item;
import net.minecraft.item.ItemArmor;
import net.minecraft.item.ItemBow;
import net.minecraft.item.ItemHoe;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import net.minecraft.item.ItemTool;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

final class GtRecipeReader {
    /** EBF.validateRecipe 比较 mSpecialValue。砖高炉的特殊值不是工业高炉温度。 */
    static int requiredHeat(String map, GTRecipe recipe) {
        if ("gt.recipe.blastfurnace".equals(map) && recipe.mSpecialValue > 0) return recipe.mSpecialValue;
        try {
            Integer heat = recipe.getMetadataOrDefault(GTRecipeConstants.COIL_HEAT, 0);
            return heat == null ? 0 : Math.max(0, heat);
        } catch (RuntimeException | LinkageError ignored) {
            return 0;
        }
    }

    private GtRecipeReader() {}

    // GTNH 2.9.0 的物品装罐和流体灌装共用 RecipeMaps.cannerRecipes。
    static final String CANNER_MAP = "gt.recipe.canner";

    private static final int MAX_GT_RECIPES_PER_MAP = 2000;
    private static final int MAX_GT_FLUID_RECIPES_PER_MAP = 2000;

    private static final Set<String> SKIPPED_RECIPE_MAPS = new HashSet<>(Arrays.asList(
            "gt.recipe.scanner",
            "gt.recipe.replicator",
            "gt.recipe.massfab",
            "gt.recipe.uuamplifier",
            "gt.recipe.fakecuttingsaw"
    ));

    static int index(Map<ItemMetaKey, List<IndexedGtRecipe>> gtByExact,
                     Map<String, List<IndexedGtRecipe>> gtByFluidName,
                     Map<Item, List<IndexedGtRecipe>> gtByItem) {
        if (!GtMachineInspector.isGregTechLoaded()) return 0;
        int total = 0;
        try {
            var maps = Collections.newSetFromMap(new java.util.IdentityHashMap<RecipeMap<?>, Boolean>());
            for (RecipeMap<?> map : RecipeMap.ALL_RECIPE_MAPS.values()) {
                if (!maps.add(map)) continue;
                if (map == null || map.unlocalizedName == null || map.unlocalizedName.isEmpty()) continue;
                String mapName = map.unlocalizedName;
                if (skipsMap(mapName)) continue;

                boolean isCanner = CANNER_MAP.equals(mapName);
                boolean isArcFurnaceMap = mapName.contains("arcfurnace");
                boolean isCauldronMap = "gt.recipe.cauldron".equals(mapName);

                var seen = Collections.newSetFromMap(new java.util.IdentityHashMap<GTRecipe, Boolean>());
                for (GTRecipe r : map.getAllRecipes()) {
                    if (!seen.add(r)) continue;
                    if (!isAvailable(mapName, r, isCauldronMap)) continue;
                    if (isArcFurnaceMap || mapName.contains("macerator")
                            || mapName.contains("extractor") || mapName.contains("hammer") || mapName.contains("alloysmelter")) {
                        if (isUndesirableDecompressionRecipe(mapName, r)) {
                            continue;
                        }
                    }
                    boolean hasItemIn = r.mInputs != null && r.mInputs.length > 0;
                    boolean hasFluidIn = r.mFluidInputs != null && r.mFluidInputs.length > 0;
                    boolean hasSpecialIn = hasValidSpecialItem(r.mSpecialItems);
                    if (!hasItemIn && !hasFluidIn && !hasSpecialIn) continue;
                    // 预检测输入中是否包含满流体容器，供下方过滤「排空满单元换取空单元」的反向配方
                    boolean hasFilledContainerInput = hasAnyFilledFluidContainerInput(r);

                    // 包括低概率副产物，例如闪锌矿电解的第三槽有 9.17% 概率出镓粉。
                    // 规划时仍要检查实际机器有没有对应的输出槽。
                    if (r.mOutputs != null) {
                        for (int i = 0; i < r.mOutputs.length; i++) {
                            ItemStack outStack = r.mOutputs[i];
                            if (outStack == null || outStack.getItem() == null || outStack.stackSize <= 0) continue;
                            int chance = (r.mOutputChances != null && i < r.mOutputChances.length) ? r.mOutputChances[i] : 10000;
                            if (chance <= 0) continue;
                            // 排空一个满单元会得到空单元，不能把这种循环计作新容器的来源。
                            if (ContainerCanningFilterPolicy.shouldSkipFilledToEmptyContainerOutput(
                                    ItemKeyAdapter.isEmptyFluidContainer(outStack), hasFilledContainerInput)) {
                                continue;
                            }

                            Item item = outStack.getItem();
                            ItemMetaKey key = new ItemMetaKey(item, outStack.getItemDamage());
                            IndexedGtRecipe entry = new IndexedGtRecipe(mapName, r, i);
                            gtByExact.computeIfAbsent(key, k -> new ArrayList<>(4)).add(entry);
                            List<IndexedGtRecipe> byItem = gtByItem.computeIfAbsent(item, k -> new ArrayList<>(4));
                            if (byItem.size() < 256) {
                                byItem.add(entry);
                            } else InGameRecipeSource.reportLimit("GT wildcard", 256, item);
                            // 若机器产出装满流体的单元（例如单方块电解机 -> 氧气单元/氢气单元），
                            // 同时将其索引到对应流体名称名下，以便下游流体工序可直接倾倒使用。
                            if (!isCanner) {
                                FluidStack cellFluid = ItemKeyAdapter.getContainedFluid(outStack);
                                if (cellFluid != null && cellFluid.getFluid() != null && cellFluid.amount > 0) {
                                    String fname = cellFluid.getFluid().getName().toLowerCase(Locale.ROOT);
                                    if (FluidSupply.canSupply(fname, mapName)) {
                                        gtByFluidName.computeIfAbsent(fname, k -> new ArrayList<>(4))
                                                .add(new IndexedGtRecipe(mapName, r, 10000 + i));
                                    }
                                }
                            }
                            total++;
                        }
                    }

                    // 装罐机也有真实的流体产出，例如炽热之泪瓶。只排除上面满单元映射回原液的自循环。
                    if (r.mFluidOutputs != null) {
                        for (int i = 0; i < r.mFluidOutputs.length; i++) {
                            FluidStack fs = r.mFluidOutputs[i];
                            if (fs == null || fs.getFluid() == null || fs.amount <= 0) continue;
                            int chance = (r.mFluidOutputChances != null && i < r.mFluidOutputChances.length)
                                    ? r.mFluidOutputChances[i] : 10000;
                            if (chance <= 0) continue;

                            String fname = fs.getFluid().getName().toLowerCase(Locale.ROOT);
                            if (!FluidSupply.canSupply(fname, mapName)) continue;
                            IndexedGtRecipe entry = new IndexedGtRecipe(mapName, r, -1 - i);
                            gtByFluidName.computeIfAbsent(fname, k -> new ArrayList<>(4)).add(entry);
                            total++;
                        }
                    }
                }
            }
        } catch (LinkageError | RuntimeException e) {
            GtnhRtsMod.LOG.warn("Error indexing GregTech RecipeMaps: {}", e.getMessage());
        }
        return total;
    }

    static boolean skipsMap(String mapName) {
        return SKIPPED_RECIPE_MAPS.contains(mapName) || PinnedRecipeSpec.unsupportedDisplayMap(mapName);
    }

    static boolean isAvailable(String mapName, GTRecipe recipe, boolean isCauldronMap) {
        if (recipe == null || !recipe.mEnabled || recipe.mHidden || (!isCauldronMap && recipe.mFakeRecipe)) {
            return false;
        }
        if (Boolean.TRUE.equals(recipe.getMetadataOrDefault(GTRecipeConstants.LOW_GRAVITY, Boolean.FALSE))) {
            return false;
        }
        if (recipe.isNBTSensitive && (!ExactRecipeTags.register(recipe.mInputs)
                || !ExactRecipeTags.register(recipe.mOutputs))) return false;
        // 原料粉碎和玻璃熔化等正向配方也可能有 RECYCLE 标记。
        boolean recycling = Boolean.TRUE.equals(recipe.getMetadataOrDefault(GTRecipeConstants.RECYCLE, Boolean.FALSE));
        return !recycling || isLegitForwardCrushingRecipe(mapName, recipe) || isForwardShaping(mapName, recipe);
    }

    /** 检查 GT 配方固体输入槽中是否包含任何已盛装流体的满流体容器物品。 */
    static boolean hasAnyFilledFluidContainerInput(GTRecipe r) {
        if (r == null || r.mInputs == null) return false;
        for (ItemStack in : r.mInputs) {
            if (in != null && in.getItem() != null && in.stackSize > 0
                    && ItemKeyAdapter.getContainedFluid(in) != null) {
                return true;
            }
        }
        return false;
    }

    // 正向成型即使标有 RECYCLE 也要保留。读取候选和生成 RecipeStep 必须使用相同的判断。
    private static boolean isForwardShaping(String mapName, GTRecipe recipe) {
        if (formsLongRod(mapName, recipe)) return true;
        if (!"gt.recipe.alloysmelter".equals(mapName) || recipe.mInputs == null) return false;
        boolean mold = false, ingot = false;
        for (ItemStack stack : recipe.mInputs) {
            if (stack == null || stack.getItem() == null) continue;
            ItemKey key = ItemKeyAdapter.fromStack(stack);
            if (key == null) return false;
            if (stack.stackSize == 0 && RecipeSelection.isProtectedReusableMoldShapeOrTool(key)) mold = true;
            else if (stack.stackSize > 0 && RecipeSelection.isStandardMetalIngotKey(key)
                    && !RecipeDirection.isFinishedPart(key)) ingot = true;
            else return false;
        }
        return mold && ingot;
    }

    private static boolean formsLongRod(String mapName, GTRecipe recipe) {
        return isLongRodPair(mapName, recipe.mInputs, recipe.mOutputs, GtRecipeReader::materialForPrefix)
                && !hasValidSpecialItem(recipe.mSpecialItems)
                && countValidFluids(recipe.mFluidInputs) == 0 && countValidFluids(recipe.mFluidOutputs) == 0;
    }

    /** GT5U ProcessingStick 将两根同材短杆锻为一根长杆，短杆在其他回收配方中仍受保护。 */
    static <M> boolean isLongRodPair(String mapName, ItemStack[] inputs, ItemStack[] outputs,
                                    BiFunction<ItemStack, String, M> material) {
        if (!"gt.recipe.hammer".equals(mapName) || inputs == null || inputs.length != 1
                || outputs == null || outputs.length != 1) return false;
        ItemStack in = inputs[0], out = outputs[0];
        if (in == null || in.getItem() == null || in.stackSize != 2
                || out == null || out.getItem() == null || out.stackSize != 1) return false;
        M rod = material.apply(in, "stick");
        return rod != null && rod.equals(material.apply(out, "stickLong"));
    }

    private static Materials materialForPrefix(ItemStack stack, String prefix) {
        try {
            ItemData association = GTOreDictUnificator.getAssociation(stack);
            if (association == null || !association.hasValidPrefixMaterialData()
                    || !prefix.equals(association.mPrefix.name())) return null;
            Materials material = association.mMaterial.mMaterial;
            return material == Materials._NULL ? null : material;
        } catch (RuntimeException | LinkageError ex) {
            GtnhRtsMod.LOG.debug("No GT material association for {}", prefix, ex);
            return null;
        }
    }

    private static boolean isLegitForwardCrushingRecipe(String mapName, GTRecipe r) {
        if (mapName == null || r == null || r.mInputs == null || r.mInputs.length == 0) return false;
        if (!mapName.contains("macerator") && !mapName.contains("hammer") && !mapName.contains("fluidextractor")) {
            return false;
        }
        boolean hasAnyInput = false;
        for (ItemStack in : r.mInputs) {
            if (in == null || in.getItem() == null || in.stackSize <= 0 || isGtProgrammedCircuit(in)) continue;
            hasAnyInput = true;
            if (!isLegitForwardCrushStack(in)) {
                return false;
            }
        }
        return hasAnyInput;
    }

    private static boolean isLegitForwardCrushStack(ItemStack in) {
        Item item = in.getItem();
        if (item instanceof ItemArmor
                || item instanceof ItemTool
                || item instanceof ItemSword
                || item instanceof ItemHoe
                || item instanceof ItemBow
                || InGameRecipeSource.isGtMetaTool(item)) {
            return false;
        }
        String reg = "";
        String unloc = "";
        try {
            String rn = GameData.getItemRegistry().getNameForObject(item);
            if (rn != null) reg = rn;
        } catch (Throwable ignored) {}
        try {
            String u = in.getUnlocalizedName();
            if (u != null) unloc = u;
        } catch (Throwable ignored) {}

        // 1. 优先检查 GT5U 权威的 OrePrefixes
        try {
            ItemData assoc = GTOreDictUnificator.getAssociation(in);
            if (assoc != null && assoc.mPrefix != null) {
                String pname = assoc.mPrefix.name();
                if (InGameRecipeSource.isFabricatedGtPrefix(pname)) return false;
                if (InGameRecipeSource.isRawOrNaturalPrefix(pname)) return true;
            }
        } catch (Throwable ignored) {}

        // 2. 拒绝任何 GT 加工机器/外壳/框架/零件（meta >= 17000）或黑名单组件词元
        StringBuilder oreTags = new StringBuilder();
        List<String> tagList = new ArrayList<>();
        try {
            int[] ids = OreDictionary.getOreIDs(in);
            if (ids != null) {
                for (int id : ids) {
                    String tag = OreDictionary.getOreName(id);
                    if (tag != null) {
                        tagList.add(tag);
                        oreTags.append(' ').append(tag);
                    }
                }
            }
        } catch (Throwable ignored) {}
        String combined = (InGameRecipeSource.stripModNamespace(reg) + " " + unloc + oreTags).toLowerCase(Locale.ROOT);
        if (InGameRecipeSource.isUndesirableGtRecycleInput(reg, in.getItemDamage(), combined, false)) {
            return false;
        }

        // 3. 通用 OreDict 原生/自然/建材标签检查（跨所有模组生效）
        for (String tag : tagList) {
            if (InGameRecipeSource.isRawOrNaturalPrefix(tag)) return true;
        }
        return InGameRecipeSource.isLegitForwardCrushInput(reg, in.getItemDamage());
    }

    static boolean isUndesirableDecompressionRecipe(String mapName, GTRecipe r) {
        boolean isArc = mapName.contains("arcfurnace");
        boolean isAlloySmelter = mapName.contains("alloysmelter");
        boolean isMeltOrCrush = mapName.contains("fluidextractor") || mapName.contains("extractor")
                || mapName.contains("macerator") || mapName.contains("pulverizer") || mapName.contains("hammer");
        if ((!isMeltOrCrush && !isArc && !isAlloySmelter) || r.mInputs == null || r.mInputs.length == 0) return false;
        // 配方索引和可达图共用此入口。先确认成型方向，再按加工件输入排除回收。
        if (formsLongRod(mapName, r)) return false;
        // 对于合金炉，过滤掉所有使用模具（锭/粒/块/板）重熔加工零件的回收配方。
        if (isAlloySmelter) {
            boolean hasRemeltMold = false;
            for (ItemStack in : r.mInputs) {
                if (in != null && in.getItem() != null) {
                    String rn = GameData.getItemRegistry().getNameForObject(in.getItem());
                    int dm = in.getItemDamage();
                    if ("gregtech:gt.metaitem.01".equals(rn) && (dm == 32306 || dm == 32308 || dm == 32309)) {
                        hasRemeltMold = true;
                        break;
                    }
                }
            }
            if (!hasRemeltMold) return false;
        }
        boolean isFluidExtractor = mapName.contains("fluidextractor");
        boolean isMaceratorOrPulverizer = mapName.contains("macerator") || mapName.contains("pulverizer");
        String primaryFluidOut = (r.mFluidOutputs != null && r.mFluidOutputs.length > 0
                && r.mFluidOutputs[0] != null && r.mFluidOutputs[0].getFluid() != null)
                ? r.mFluidOutputs[0].getFluid().getName()
                : null;
        boolean requiresMoltenFeedstockAllowlist = isFluidExtractor
                && PrimaryFeedstockAllowlistPolicy.isMoltenOrPolymerExtractorOutput(primaryFluidOut);
        boolean requiresMetalRecoveryAllowlist = (isMaceratorOrPulverizer || isArc)
                && hasMetalOrAlloyRecoveryOutput(r);

        for (ItemStack in : r.mInputs) {
            if (in == null || in.getItem() == null || in.stackSize <= 0) continue;
            if (isGtProgrammedCircuit(in)) continue;
            Item item = in.getItem();
            if (item instanceof ItemArmor
                    || item instanceof ItemTool
                    || item instanceof ItemSword
                    || item instanceof ItemHoe
                    || item instanceof ItemBow
                    || (item.isDamageable() && !item.getHasSubtypes())
                    || InGameRecipeSource.isGtMetaTool(item)) {
                return true;
            }
            String reg = "";
            String unloc = "";
            String disp = "";
            StringBuilder oreTags = new StringBuilder();
            try {
                String rn = GameData.getItemRegistry().getNameForObject(item);
                if (rn != null) reg = rn;
            } catch (Throwable ignored) {}
            try {
                String u = in.getUnlocalizedName();
                if (u != null) unloc = u;
            } catch (Throwable ignored) {}
            try {
                String d = in.getDisplayName();
                if (d != null) disp = d;
            } catch (Throwable ignored) {}
            try {
                int[] ids = OreDictionary.getOreIDs(in);
                if (ids != null) {
                    for (int id : ids) {
                        String tag = OreDictionary.getOreName(id);
                        if (tag != null) oreTags.append(' ').append(tag);
                    }
                }
            } catch (Throwable ignored) {}

            String prefixName = null;
            if (!(isAlloySmelter && in.stackSize == 0)) {
                try {
                    ItemData assoc = GTOreDictUnificator.getAssociation(in);
                    if (assoc != null && assoc.mPrefix != null) {
                        prefixName = assoc.mPrefix.name();
                        if (InGameRecipeSource.isFabricatedGtPrefix(prefixName)) {
                            return true;
                        }
                    }
                } catch (Throwable ignored) {}
            }
            // 当合金炉带有锭/粒/块模具时，跳过重熔非原生输入的配方（保留合法的 锭+模具 / 粉+模具 / 沙子+模具 配方）
            if (isAlloySmelter && in.stackSize == 0) continue;
            String combined = (InGameRecipeSource.stripModNamespace(reg) + " " + unloc + " " + disp + oreTags).toLowerCase(Locale.ROOT);
            if (InGameRecipeSource.isUndesirableGtRecycleInput(reg, in.getItemDamage(), combined, isArc || isAlloySmelter)) {
                return true;
            }
            // 流体提取机熔化产出 molten.* 金属/玻璃/聚合物液体时，严格执行正向初级原材料白名单（默认拒绝一切未列名的成品零件）。
            if (requiresMoltenFeedstockAllowlist) {
                if (!PrimaryFeedstockAllowlistPolicy.isAllowedMoltenExtractorFeedstock(
                        reg, in.getItemDamage(), prefixName, oreTags.toString(), unloc, disp, primaryFluidOut)) {
                    return true;
                }
            }
            // 研磨机或电弧炉产出基础金属/合金粉、锭、粒时，同步执行正向初级原材料白名单，杜绝将火箭部件/燃料罐/大型流体单元/采矿管道磨粉回炉。
            if (requiresMetalRecoveryAllowlist) {
                if (!PrimaryFeedstockAllowlistPolicy.isAllowedMetalMaceratorOrArcFeedstock(
                        reg, in.getItemDamage(), prefixName, oreTags.toString(), unloc, disp)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 判断研磨机或电弧炉配方的固体产物中是否包含金属/合金粉、金属锭或金属粒（即存在对应 {@link OrePrefixes#ingot} 或标准熔融金属流体的材料）。
     * 对木末、面粉、生物糠、月岩粉、火星石粉、煤粉等无对应金属锭的非金属粉碎产物返回 {@code false}，保留全部合法自然/作物/星球岩石粉碎链。
     */
    private static boolean hasMetalOrAlloyRecoveryOutput(GTRecipe r) {
        if (r == null || r.mOutputs == null) return false;
        for (ItemStack out : r.mOutputs) {
            if (out == null || out.getItem() == null || out.stackSize <= 0) continue;
            String outReg = "";
            try {
                String rn = GameData.getItemRegistry().getNameForObject(out.getItem());
                if (rn != null) outReg = rn;
            } catch (Throwable ignored) {}
            if ("minecraft:iron_ingot".equals(outReg)
                    || "minecraft:gold_ingot".equals(outReg)
                    || "minecraft:gold_nugget".equals(outReg)) {
                return true;
            }
            try {
                ItemData assoc = GTOreDictUnificator.getAssociation(out);
                if (assoc != null && assoc.mPrefix != null) {
                    String p = assoc.mPrefix.name();
                    if ("ingot".equals(p) || "nugget".equals(p)) {
                        return true;
                    }
                    if ("dust".equals(p) || "dustSmall".equals(p) || "dustTiny".equals(p)) {
                        if (assoc.mMaterial != null && assoc.mMaterial.mMaterial != null) {
                            gregtech.api.enums.Materials mat = assoc.mMaterial.mMaterial;
                            if (mat != gregtech.api.enums.Materials.Glass
                                    && mat != gregtech.api.enums.Materials.Brick
                                    && (mat.mStandardMoltenFluid != null
                                            || GTOreDictUnificator.get(OrePrefixes.ingot, mat, 1L) != null)) {
                                return true;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static boolean hasValidSpecialItem(Object specialItems) {
        if (specialItems == null) return false;
        if (specialItems instanceof ItemStack) {
            return ((ItemStack) specialItems).getItem() != null;
        }
        if (specialItems instanceof ItemStack[]) {
            for (ItemStack st : (ItemStack[]) specialItems) {
                if (st != null && st.getItem() != null) return true;
            }
            return false;
        }
        if (specialItems instanceof Iterable) {
            for (Object o : (Iterable<?>) specialItems) {
                if (o instanceof ItemStack && ((ItemStack) o).getItem() != null) return true;
            }
        }
        return false;
    }

    static List<ItemStack> extractSpecialItemStacks(Object specialItems) {
        if (specialItems == null) return Collections.emptyList();
        if (specialItems instanceof ItemStack) {
            ItemStack st = (ItemStack) specialItems;
            return st.getItem() != null ? Collections.singletonList(st) : Collections.emptyList();
        }
        if (specialItems instanceof ItemStack[]) {
            ItemStack[] arr = (ItemStack[]) specialItems;
            List<ItemStack> out = new ArrayList<>(arr.length);
            for (ItemStack st : arr) {
                if (st != null && st.getItem() != null) out.add(st);
            }
            return out;
        }
        if (specialItems instanceof Iterable) {
            List<ItemStack> out = new ArrayList<>();
            for (Object o : (Iterable<?>) specialItems) {
                if (o instanceof ItemStack && ((ItemStack) o).getItem() != null) {
                    out.add((ItemStack) o);
                }
            }
            return out;
        }
        return Collections.emptyList();
    }

    // 首次解析 PE 时对照单方块化反的当前注册表。只补预热快照遗漏的流体槽，
    // 不把返还的空单元当成目标，也不在整合包移除配方时凭空补写配方。
    static List<IndexedGtRecipe> withLivePolymerizationRecipes(List<IndexedGtRecipe> indexed, String fluid) {
        String machine = "gt.recipe.chemicalreactor";
        RecipeMap<?> map = RecipeMap.ALL_RECIPE_MAPS.get(machine);
        if (map == null) return indexed;
        List<IndexedGtRecipe> merged = indexed == null ? new ArrayList<>() : new ArrayList<>(indexed);
        Set<GTRecipe> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (IndexedGtRecipe entry : merged) {
            if (entry.outputIdx < 0 && machine.equals(entry.recipeMapName)) seen.add(entry.recipe);
        }
        int before = seen.size();
        for (GTRecipe recipe : map.getAllRecipes()) {
            if (recipe == null || seen.contains(recipe) || recipe.mFluidOutputs == null
                    || !isAvailable(machine, recipe, false)) continue;
            for (int i = 0; i < recipe.mFluidOutputs.length; i++) {
                FluidStack out = recipe.mFluidOutputs[i];
                if (out == null || out.getFluid() == null || out.amount <= 0
                        || !fluid.equalsIgnoreCase(out.getFluid().getName()) || recipe.getFluidOutputChance(i) < 10000) continue;
                merged.add(new IndexedGtRecipe(machine, recipe, -1 - i));
                seen.add(recipe);
                break;
            }
        }
        GtnhRtsMod.LOG.debug("PE single-block reactor recipes: {} indexed, {} added from GT", before, seen.size() - before);
        return merged;
    }

    static void collect(List<IndexedGtRecipe> indexedList, List<RecipeStep> out) {
        if (indexedList == null || indexedList.isEmpty()) return;
        // 先按电压（mEUt）升序排列，防止 LV/MV/HV 早期配方被后期 UV/MAX 高压配方挤出候选列表。
        List<IndexedGtRecipe> sorted = new ArrayList<>(indexedList);
        sorted.sort((a, b) -> Integer.compare(a.recipe.mEUt, b.recipe.mEUt));

        Map<String, Integer> perMapCount = new HashMap<>();
        int added = 0;
        for (IndexedGtRecipe entry : sorted) {
            int cap = entry.outputIdx < 0 ? MAX_GT_FLUID_RECIPES_PER_MAP : MAX_GT_RECIPES_PER_MAP;
            int mapSoFar = perMapCount.getOrDefault(entry.recipeMapName, 0);
            if (mapSoFar >= cap) {
                InGameRecipeSource.reportLimit("GT map " + entry.recipeMapName, cap, entry.outputIdx);
                continue;
            }
            GTRecipe r = entry.recipe;
            var chances = GtOutputBatch.Chances.forRecipe(entry.recipeMapName, r);

            ItemKey matchedOutKey;
            int primaryOutCount;
            GtOutputBatch itemBatch = null, fluidBatch = null;
            if (entry.outputIdx >= 10000) {
                // 流体单元形式的流体产出（例如电解机产出氧气单元 -> 可直接满足 fluid:oxygen 需求）
                int itemIdx = entry.outputIdx - 10000;
                ItemStack cellStack = r.mOutputs[itemIdx];
                FluidStack cfs = ItemKeyAdapter.getContainedFluid(cellStack);
                matchedOutKey = ItemKeyAdapter.fromFluid(cfs);
                primaryOutCount = (cfs != null && cellStack != null) ? cfs.amount * cellStack.stackSize : 0;
            } else if (entry.outputIdx >= 0) {
                ItemStack outStack = r.mOutputs[entry.outputIdx];
                matchedOutKey = ItemKeyAdapter.fromStack(outStack);
                itemBatch = GtOutputBatch.of(r.mOutputs, chances.items(), entry.outputIdx);
                // Keep a single candidate for the physical recipe. Both stacks still occupy output slots.
                if (entry.outputIdx != itemBatch.first()) continue;
                primaryOutCount = itemBatch.amount();
            } else {
                int flIdx = -1 - entry.outputIdx;
                FluidStack fs = r.mFluidOutputs[flIdx];
                matchedOutKey = ItemKeyAdapter.fromFluid(fs);
                fluidBatch = GtOutputBatch.ofFluid(r.mFluidOutputs, chances.fluids(), flIdx);
                if (flIdx != fluidBatch.first()) continue;
                primaryOutCount = fluidBatch.amount();
            }
            if (matchedOutKey == null || primaryOutCount <= 0) continue;

            List<IngredientSpec> inputs = new ArrayList<>();
            int requiredCircuit = -1;
            boolean validInputs = true;

            // 物品输入（通过 GTRecipe_WithAlt.mOreDictAlt/mOreDictIds、
            // GTOreDictUnificator.getAssociation 以及 Forge OreDict 通配符家族进行通用 GT5U 通配符展开）
            if (r.mInputs != null) {
                for (int inIdx = 0; inIdx < r.mInputs.length; inIdx++) {
                    ItemStack inStack = r.mInputs[inIdx];
                    if (inStack == null || inStack.getItem() == null) continue;
                    ItemKey inKey = ItemKeyAdapter.fromStack(inStack);
                    if (inKey == null) {
                        validInputs = false;
                        break;
                    }
                    if (isGtProgrammedCircuit(inStack)) {
                        requiredCircuit = inStack.getItemDamage();
                        inputs.add(IngredientSpec.circuit(requiredCircuit));
                    } else if (inStack.stackSize == 0 || (inStack.stackSize == 1 && r.getInputChance(inIdx) == 0)) {
                        List<ItemKey> oreAlts = r.isNBTSensitive ? null : GtIngredientAlternatives.expandGtRecipeInputKeys(r, inIdx, inStack, inKey);
                        if (oreAlts != null && !oreAlts.isEmpty()) {
                            inputs.add(IngredientSpec.tool(oreAlts, inKey.displayName));
                        } else {
                            inputs.add(IngredientSpec.nonConsumedCatalyst(inKey));
                        }
                    } else {
                        List<ItemKey> oreAlts = r.isNBTSensitive ? null : GtIngredientAlternatives.expandGtRecipeInputKeys(r, inIdx, inStack, inKey);
                        if (oreAlts != null && !oreAlts.isEmpty()) {
                            inputs.add(IngredientSpec.consumedAny(oreAlts, inStack.stackSize, inKey.displayName)
                                    .withConsumptionChance(r.getInputChance(inIdx)));
                        } else {
                            inputs.add(IngredientSpec.consumed(inKey, inStack.stackSize).withConsumptionChance(r.getInputChance(inIdx)));
                        }
                    }
                }
            }

            // 特殊槽位催化剂/工具输入（r.mSpecialItems：支持单个 ItemStack 或 ItemStack[]）
            List<ItemStack> controllerItems = Collections.emptyList();
            if (validInputs && RecipeStep.requiresControllerItem(entry.recipeMapName)) {
                controllerItems = extractSpecialItemStacks(r.mSpecialItems);
                if (controllerItems.isEmpty()) continue;
            } else if (validInputs && r.mSpecialItems != null) {
                List<ItemStack> specialStacks = extractSpecialItemStacks(r.mSpecialItems);
                if (!specialStacks.isEmpty()) {
                    if (specialStacks.size() == 1 && isGtProgrammedCircuit(specialStacks.get(0))) {
                        if (requiredCircuit < 0) {
                            requiredCircuit = specialStacks.get(0).getItemDamage();
                            inputs.add(IngredientSpec.circuit(requiredCircuit));
                        }
                    } else {
                        List<ItemKey> spAlts = new ArrayList<>();
                        String spLabel = null;
                        for (ItemStack sp : specialStacks) {
                            if (isGtProgrammedCircuit(sp)) continue;
                            ItemKey spKey = ItemKeyAdapter.fromStack(sp);
                            if (spKey == null) continue;
                            if (spLabel == null) spLabel = spKey.displayName;
                            List<ItemKey> expanded = GtIngredientAlternatives.expandGtRecipeInputKeys(r, -1, sp, spKey);
                            if (expanded != null && !expanded.isEmpty()) {
                                for (ItemKey ek : expanded) {
                                    if (!spAlts.contains(ek) && spAlts.size() < InGameRecipeSource.MAX_ORE_ALTERNATIVES) {
                                        spAlts.add(ek);
                                    }
                                }
                            } else if (!spAlts.contains(spKey) && spAlts.size() < InGameRecipeSource.MAX_ORE_ALTERNATIVES) {
                                spAlts.add(spKey);
                            }
                        }
                        if (spAlts.isEmpty()) {
                            validInputs = false;
                        } else if (spAlts.size() == 1) {
                            inputs.add(IngredientSpec.nonConsumedCatalyst(spAlts.get(0)));
                        } else {
                            inputs.add(IngredientSpec.tool(spAlts, spLabel != null ? spLabel : spAlts.get(0).displayName));
                        }
                    }
                }
            }

            // 流体输入（在收集完全部流体槽位后，一并展开 GTRecipe.mAltFluidInputs 通配流体替代项）
            boolean isCauldronMap = "gt.recipe.cauldron".equals(entry.recipeMapName);
            List<Integer> diffAltSpecIndices = null;
            List<List<IngredientSpec>> diffAltSpecLists = null;
            if (validInputs && !isCauldronMap && r.mFluidInputs != null) {
                for (int flIdx = 0; flIdx < r.mFluidInputs.length; flIdx++) {
                    FluidStack flIn = r.mFluidInputs[flIdx];
                    if (flIn == null || flIn.getFluid() == null || flIn.amount <= 0) continue;
                    ItemKey flKey = ItemKeyAdapter.fromFluid(flIn);
                    if (flKey == null) {
                        validInputs = false;
                        break;
                    }
                    List<ItemKey> sameAmtAlts = new ArrayList<>();
                    sameAmtAlts.add(flKey);
                    List<IngredientSpec> diffAmtSpecs = null;
                    if (r.mAltFluidInputs != null && flIdx < r.mAltFluidInputs.length && r.mAltFluidInputs[flIdx] != null) {
                        for (FluidStack altFl : r.mAltFluidInputs[flIdx]) {
                            if (altFl == null || altFl.getFluid() == null || altFl.amount <= 0) continue;
                            ItemKey altKey = ItemKeyAdapter.fromFluid(altFl);
                            if (altKey == null) continue;
                            if (altFl.amount == flIn.amount) {
                                if (!sameAmtAlts.contains(altKey)) sameAmtAlts.add(altKey);
                            } else {
                                if (diffAmtSpecs == null) diffAmtSpecs = new ArrayList<>(3);
                                if (diffAmtSpecs.size() < 3) {
                                    diffAmtSpecs.add(IngredientSpec.consumed(altKey, altFl.amount)
                                        .withConsumptionChance(r.getFluidInputChance(flIdx)));
                                } else InGameRecipeSource.reportLimit("GT fluid quantities", 3, entry.recipeMapName);
                            }
                        }
                    }
                    int specIndex = inputs.size();
                    if (sameAmtAlts.size() > 1) {
                        inputs.add(IngredientSpec.consumedAny(sameAmtAlts, flIn.amount, flKey.displayName)
                                .withConsumptionChance(r.getFluidInputChance(flIdx)));
                    } else {
                        inputs.add(IngredientSpec.consumed(flKey, flIn.amount).withConsumptionChance(r.getFluidInputChance(flIdx)));
                    }
                    if (diffAmtSpecs != null && !diffAmtSpecs.isEmpty()) {
                        if (diffAltSpecIndices == null) {
                            diffAltSpecIndices = new ArrayList<>(2);
                            diffAltSpecLists = new ArrayList<>(2);
                        }
                        diffAltSpecIndices.add(specIndex);
                        diffAltSpecLists.add(diffAmtSpecs);
                    }
                }
            }
            if (!validInputs || inputs.isEmpty()) continue;

            List<List<IngredientSpec>> extraAltFluidInputVariants = (diffAltSpecIndices != null)
                    ? InGameRecipeSource.expandDiffAmountFluidVariants(inputs, diffAltSpecIndices, diffAltSpecLists)
                    : Collections.emptyList();

            // 额外物品与流体副产物（仅记录 100% 必掉产出）
            // 注意：切勿同时追加满流体单元 ItemKey（#fluid=...）和独立的 fluid:... mB 条目 ——
            // 满流体单元 ItemKey 本身已能同时满足单元物品需求与 fluid:... 流体需求，重复添加会导致凭空双倍造物。
            List<RecipeStep.ItemAmount> extras = new ArrayList<>();
            List<ItemKey> optional = new ArrayList<>();
            int skipItemIdx = entry.outputIdx >= 10000 ? (entry.outputIdx - 10000) : entry.outputIdx;
            if (r.mOutputs != null) {
                for (int i = 0; i < r.mOutputs.length; i++) {
                    if (i == skipItemIdx || itemBatch != null && itemBatch.includes(r.mOutputs, chances.items(), i)) continue;
                    ItemStack extra = r.mOutputs[i];
                    if (extra != null && extra.stackSize > 0) {
                        int chance = chances.item(i);
                        if (chance <= 0) continue;
                        ItemKey ek = ItemKeyAdapter.fromStack(extra);
                        if (ek == null) continue;
                        if (chance >= 10000) extras.add(new RecipeStep.ItemAmount(ek, extra.stackSize));
                        else optional.add(ek);
                    }
                }
            }
            if (r.mFluidOutputs != null) {
                for (int i = 0; i < r.mFluidOutputs.length; i++) {
                    if (fluidBatch != null && fluidBatch.includesFluid(r.mFluidOutputs, chances.fluids(), i)) continue;
                    FluidStack extraFl = r.mFluidOutputs[i];
                    if (extraFl != null && extraFl.getFluid() != null && extraFl.amount > 0) {
                        int chance = chances.fluid(i);
                        if (chance <= 0) continue;
                        ItemKey ek = ItemKeyAdapter.fromFluid(extraFl);
                        if (ek == null) continue;
                        if (chance >= 10000) extras.add(new RecipeStep.ItemAmount(ek, extraFl.amount));
                        else optional.add(ek);
                    }
                }
            }

            int reqHeat = requiredHeat(entry.recipeMapName, r);

            boolean reqCleanroom = false;
            boolean isRecycle = false;
            try {
                reqCleanroom = Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.CLEANROOM, Boolean.FALSE));
                isRecycle = Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.RECYCLE, Boolean.FALSE))
                        && !isForwardShaping(entry.recipeMapName, r);
            } catch (Throwable ignored) {}

            // 满单元按所含流体查询时，仍继承原物品槽的概率。
            int outChance = skipItemIdx >= 0 ? chances.item(skipItemIdx) : chances.fluid(-1 - entry.outputIdx);
            if (outChance <= 0) continue;
            // 蒸馏塔各层和概率流体目标都需要保留实际输出罐，不能因本批可能落空就省掉目标罐。
            boolean allTanks = entry.recipeMapName.contains("distillationtower") || fluidBatch != null && outChance < 10000;
            int actualFlOutSlots = isCauldronMap ? 0
                    : (allTanks ? countValidFluids(r.mFluidOutputs) : countGuaranteedFluids(r.mFluidOutputs, r.mFluidOutputChances));
            int primaryOutSlotIdx = entry.outputIdx >= 10000
                    ? (entry.outputIdx - 10000)
                    : Math.max(0, entry.outputIdx);
            int minTier = isCauldronMap ? 0 : RecipeStep.euToTier(r.mEUt);
            RecipeStep.Kind stepKind = isCauldronMap ? RecipeStep.Kind.CAULDRON_WASH : RecipeStep.Kind.GT_MACHINE;
            // outputIdx >= 10000 表示由机器产出的满流体单元反向映射出的流体生产步骤，使用 gt_cellfl: 前缀防止被储罐直灌二次套娃包装
            String rid = (entry.outputIdx >= 10000 ? "gt_cellfl:" : "gt:")
                    + entry.recipeMapName + ":" + added + ":" + matchedOutKey.canonicalKey();
            out.add(new RecipeStep(
                    rid,
                    stepKind,
                    entry.recipeMapName,
                    minTier,
                    requiredCircuit,
                    reqHeat,
                    reqCleanroom,
                    isRecycle,
                    outChance,
                    actualFlOutSlots,
                    primaryOutSlotIdx,
                    isCauldronMap ? 10 : Math.max(1, r.mDuration),
                    inputs,
                    Collections.emptyList(),
                    false,
                    matchedOutKey,
                    primaryOutCount,
                    extras
            ).withControllerItems(controllerItems).withPrimarySlots(itemBatch == null ? 1 : itemBatch.slots())
                    .withProductsOf(r, 0, optional));
            if (!extraAltFluidInputVariants.isEmpty()) {
                for (int vIdx = 0; vIdx < extraAltFluidInputVariants.size(); vIdx++) {
                    List<IngredientSpec> altInputs = extraAltFluidInputVariants.get(vIdx);
                    out.add(new RecipeStep(
                            rid + ":flalt" + vIdx,
                            stepKind,
                            entry.recipeMapName,
                            minTier,
                            requiredCircuit,
                            reqHeat,
                            reqCleanroom,
                            isRecycle,
                            outChance,
                            actualFlOutSlots,
                            primaryOutSlotIdx,
                            isCauldronMap ? 10 : Math.max(1, r.mDuration),
                            altInputs,
                            Collections.emptyList(),
                            false,
                            matchedOutKey,
                            primaryOutCount,
                            extras
                    ).withControllerItems(controllerItems).withPrimarySlots(itemBatch == null ? 1 : itemBatch.slots())
                            .withProductsOf(r, vIdx + 1, optional));
                }
            }
            perMapCount.put(entry.recipeMapName, mapSoFar + 1);
            added++;
        }
    }

    static boolean isGtProgrammedCircuit(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String reg = GameData.getItemRegistry().getNameForObject(stack.getItem());
        if (reg != null && reg.contains("integrated_circuit")) return true;
        try {
            String unloc = stack.getUnlocalizedName();
            return unloc != null && unloc.contains("integrated_circuit");
        } catch (Throwable ignored) {
            return false;
        }
    }

    static int extractProgrammedCircuit(ItemStack[] arr) {
        if (arr == null) return -1;
        for (ItemStack s : arr) {
            if (s != null && isGtProgrammedCircuit(s)) {
                return s.getItemDamage();
            }
        }
        return -1;
    }

    static int countValidFluids(FluidStack[] arr) {
        if (arr == null) return 0;
        int c = 0;
        for (FluidStack f : arr) if (f != null && f.getFluid() != null && f.amount > 0) c++;
        return c;
    }

    static int countGuaranteedFluids(FluidStack[] arr, int[] chances) {
        if (arr == null) return 0;
        int c = 0;
        for (int i = 0; i < arr.length; i++) {
            FluidStack f = arr[i];
            if (f != null && f.getFluid() != null && f.amount > 0) {
                int ch = (chances != null && i < chances.length) ? chances[i] : 10000;
                if (ch >= 10000) c++;
            }
        }
        return c;
    }

    static int countValidNonCircuitItems(ItemStack[] arr) {
        if (arr == null) return 0;
        int c = 0;
        for (ItemStack s : arr) if (s != null && s.getItem() != null && !isGtProgrammedCircuit(s)) c++;
        return c;
    }

    static int countGuaranteedItems(ItemStack[] arr, int[] chances) {
        if (arr == null) return 0;
        int c = 0;
        for (int i = 0; i < arr.length; i++) {
            ItemStack s = arr[i];
            if (s != null && s.getItem() != null && s.stackSize > 0) {
                int ch = (chances != null && i < chances.length) ? chances[i] : 10000;
                if (ch >= 10000) c++;
            }
        }
        return c;
    }
}
