package com.gtnhrts.production.recipe;

import com.gtnhrts.compat.CutCornersFurnaceTiming;
import com.gtnhrts.production.recipe.InGameRecipeSource.IndexedFurnace;
import com.gtnhrts.production.recipe.ItemKeyAdapter.ItemMetaKey;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.item.Item;
import net.minecraft.item.ItemArmor;
import net.minecraft.item.ItemBow;
import net.minecraft.item.ItemHoe;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import net.minecraft.item.ItemTool;
import net.minecraft.item.crafting.FurnaceRecipes;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class FurnaceRecipeReader {
    private FurnaceRecipeReader() {}

    @SuppressWarnings("unchecked")
    static int index(Map<ItemMetaKey, List<IndexedFurnace>> furnaceByExact,
                                    Map<Item, List<IndexedFurnace>> furnaceByItem) {
        int total = 0;
        Map<ItemStack, ItemStack> smelting = FurnaceRecipes.smelting().getSmeltingList();
        if (smelting == null) return 0;
        Set<ItemMetaKey> inputKeys = new HashSet<>();
        Set<ItemMetaKey> duplicateKeys = new HashSet<>();
        for (ItemStack in : smelting.keySet()) {
            if (in == null || in.getItem() == null) continue;
            ItemMetaKey key = new ItemMetaKey(in.getItem(), in.getItemDamage());
            if (!inputKeys.add(key)) duplicateKeys.add(key);
        }
        for (Map.Entry<ItemStack, ItemStack> e : smelting.entrySet()) {
            ItemStack in = e.getKey();
            ItemStack out = e.getValue();
            if (in == null || in.getItem() == null || out == null || out.getItem() == null || out.stackSize <= 0) continue;
            // 彻底剔除所有熔炉回收/拆解配方（如板/齿轮/工具/护甲/机器 -> 金属锭）
            if (isFurnaceRecycleInput(in)) continue;
            // 原版表可以同时包含通配和精确条目。只对有歧义的条目查询实际生效的产物，
            // 避免索引整个熔炼表时重复线性扫描每一条普通配方。
            List<ItemKey> wildcardInputs = Collections.emptyList();
            if (in.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
                wildcardInputs = new ArrayList<>();
                addFurnaceInputIfMatching(in, out, wildcardInputs);
                if (wildcardInputs.isEmpty()) continue;
            } else if (duplicateKeys.contains(new ItemMetaKey(in.getItem(), in.getItemDamage()))
                    || inputKeys.contains(new ItemMetaKey(in.getItem(), OreDictionary.WILDCARD_VALUE))) {
                if (!ItemStack.areItemStacksEqual(FurnaceRecipes.smelting().getSmeltingResult(in), out)) continue;
            }
            Item item = out.getItem();
            IndexedFurnace entry = new IndexedFurnace(in, out, wildcardInputs);
            furnaceByExact.computeIfAbsent(new ItemMetaKey(item, out.getItemDamage()), k -> new ArrayList<>(2)).add(entry);
            furnaceByItem.computeIfAbsent(item, k -> new ArrayList<>(2)).add(entry);
            total++;
        }
        return total;
    }

    static void collect(List<IndexedFurnace> list, List<RecipeStep> out) {
        if (list == null || list.isEmpty()) return;
        int cookTicks = CutCornersFurnaceTiming.currentTicks();
        for (IndexedFurnace entry : list) {
            ItemKey inKey = ItemKeyAdapter.fromStack(entry.input);
            ItemKey outKey = ItemKeyAdapter.fromStack(entry.output);
            if (inKey == null || outKey == null) continue;
            List<ItemKey> oreAlts = expandFurnaceOreInputKeys(entry, inKey);
            if (oreAlts.isEmpty()) continue;
            IngredientSpec inSpec = IngredientSpec.consumedAny(oreAlts, 1, inKey.displayName);

            out.add(new RecipeStep(
                    "furnace:" + inKey.canonicalKey() + "->" + outKey.canonicalKey(),
                    RecipeStep.Kind.SMELTING,
                    "vanilla:furnace",
                    0,
                    -1,
                    0,
                    false,
                    false,
                    cookTicks,
                    Collections.singletonList(inSpec),
                    Collections.emptyList(),
                    false,
                    outKey,
                    entry.output.stackSize,
                    Collections.emptyList()
            ));
        }
    }

    /**
     * 为原版熔炉烧炼配方展开同材质矿辞等价原料（如 {@code dustIron} 同时兼容 GT 铁粉与 EIO 铁粉），
     * 并将原键与 {@code gregtech:} 官方统一变体排在前列。
     */
    private static List<ItemKey> expandFurnaceOreInputKeys(IndexedFurnace entry, ItemKey input) {
        ItemStack inStack = entry.input, expectedOutput = entry.output;
        // index() already verified duplicate/wildcard precedence. Avoid rescanning the full smelting map per row.
        List<ItemKey> alts = new ArrayList<>(entry.wildcardInputs);
        if (inStack.getItemDamage() != OreDictionary.WILDCARD_VALUE) alts.add(input);
        if (alts.isEmpty()) return alts;
        try {
            int[] ids = OreDictionary.getOreIDs(inStack);
            if (ids != null) {
                for (int id : ids) {
                    String tag = OreDictionary.getOreName(id);
                    if (!isSmeltingOreExpandableTag(tag) || !OreDictionary.doesOreNameExist(tag)) continue;
                    List<ItemStack> ores = OreDictionary.getOres(tag);
                    if (ores == null) continue;
                    // 优先加入 gregtech: 官方变体，再加入其余跨模组等价变体
                    for (ItemStack ore : ores) {
                        if (ore != null && ore.getItem() != null) {
                            String rn = ItemKeyAdapter.getCachedRegistryId(ore.getItem());
                            if (rn != null && rn.startsWith("gregtech:")) {
                                addFurnaceInputIfMatching(ore, expectedOutput, alts);
                            }
                        }
                        if (alts.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                    }
                    for (ItemStack ore : ores) {
                        addFurnaceInputIfMatching(ore, expectedOutput, alts);
                        if (alts.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return alts;
    }

    private static void addFurnaceInputIfMatching(ItemStack candidate, ItemStack expectedOutput, List<ItemKey> alts) {
        if (candidate == null || candidate.getItem() == null || alts.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) return;
        if (candidate.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
            // 某个具体 meta 可能覆盖通配烧炼配方，只加入查过产物的具体变体。
            Item item = candidate.getItem();
            addConcreteFurnaceInput(new ItemStack(item, 1, 0), expectedOutput, alts);
            if (item.getHasSubtypes()) {
                List<ItemStack> variants = new ArrayList<>();
                try {
                    item.getSubItems(item, null, variants);
                } catch (LinkageError | RuntimeException ignored) {
                    return;
                }
                for (ItemStack variant : variants) {
                    addConcreteFurnaceInput(variant, expectedOutput, alts);
                    if (alts.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                }
            }
        } else {
            addConcreteFurnaceInput(candidate, expectedOutput, alts);
        }
    }

    private static void addConcreteFurnaceInput(ItemStack candidate, ItemStack expectedOutput, List<ItemKey> alts) {
        if (candidate == null || candidate.getItem() == null || candidate.getItemDamage() == OreDictionary.WILDCARD_VALUE) return;
        // 共享矿辞的粉末可以烧出不同的锭。按当前熔炉实际产物（含数量、meta 和 NBT）确认。
        ItemStack result = FurnaceRecipes.smelting().getSmeltingResult(candidate);
        if (ItemStack.areItemStacksEqual(result, expectedOutput)) GtIngredientAlternatives.addAltItemKey(candidate, alts);
    }

    private static boolean isSmeltingOreExpandableTag(String tag) {
        if (tag == null || tag.length() < 4) return false;
        return (tag.startsWith("dust") && !tag.startsWith("dustTiny") && !tag.startsWith("dustSmall"))
                || (tag.startsWith("ore") && !"ore".equals(tag))
                || tag.startsWith("crushed")
                || (tag.startsWith("ingot") && !tag.startsWith("ingotHot"));
    }

    private static boolean isFurnaceRecycleInput(ItemStack in) {
        if (in == null || in.getItem() == null) return false;
        Item item = in.getItem();
        if (item instanceof ItemArmor
                || item instanceof ItemTool
                || item instanceof ItemSword
                || item instanceof ItemHoe
                || item instanceof ItemBow
                || InGameRecipeSource.isGtMetaTool(item)) {
            return true;
        }
        String reg = "";
        String unloc = "";
        String disp = "";
        StringBuilder oreTags = new StringBuilder();
        try {
            String rn = GameData.getItemRegistry().getNameForObject(item);
            if (rn != null) reg = InGameRecipeSource.stripModNamespace(rn);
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
        return InGameRecipeSource.isFurnaceRecycleInputToken((reg + " " + unloc + " " + disp + oreTags).toLowerCase(Locale.ROOT));
    }
}
