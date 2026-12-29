package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.production.recipe.InGameRecipeSource.GtUnifiedInputPolicy;
import cpw.mods.fml.common.registry.GameData;
import gregtech.api.objects.ItemData;
import gregtech.api.util.GTOreDictUnificator;
import gregtech.api.util.GTRecipe;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.List;

final class GtIngredientAlternatives {
    private GtIngredientAlternatives() {}

    private static boolean isExpandableGtOreTag(String regId, String tag) {
        if (tag == null || tag.isEmpty()) return false;
        if (tag.startsWith("craftingLens")) return true;
        return tag.startsWith("circuit") && regId != null && regId.startsWith("dreamcraft:Circuit");
    }

    /** 展开配方允许的物品和等价替代物。同一矿辞中的不同材料未必能在指定槽位互换。 */
    static List<ItemKey> expandGtRecipeInputKeys(GTRecipe recipe, int inputIdx, ItemStack inStack, ItemKey primaryKey) {
        if (inStack == null || inStack.getItem() == null || primaryKey == null) return null;
        List<ItemKey> alts = new ArrayList<>();

        // 1. GT5U GTRecipe_WithAlt 显式声明的单槽替代物品堆叠与 OreDict ID
        if (recipe instanceof GTRecipe.GTRecipe_WithAlt) {
            GTRecipe.GTRecipe_WithAlt altRec = (GTRecipe.GTRecipe_WithAlt) recipe;
            if (altRec.mOreDictAlt != null && inputIdx >= 0 && inputIdx < altRec.mOreDictAlt.length
                    && altRec.mOreDictAlt[inputIdx] != null) {
                for (ItemStack altStack : altRec.mOreDictAlt[inputIdx]) {
                    addAltItemKey(altStack, alts);
                    if (alts.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                }
            }
            if (alts.size() < InGameRecipeSource.MAX_ORE_ALTERNATIVES && altRec.mOreDictIds != null
                    && inputIdx >= 0 && inputIdx < altRec.mOreDictIds.length && altRec.mOreDictIds[inputIdx] >= 0) {
                try {
                    String oreName = OreDictionary.getOreName(altRec.mOreDictIds[inputIdx]);
                    if (oreName != null && !oreName.isEmpty() && !"Unknown".equals(oreName)
                            && OreDictionary.doesOreNameExist(oreName)) {
                        List<ItemStack> ores = OreDictionary.getOres(oreName);
                        if (ores != null) {
                            for (ItemStack ore : ores) {
                                addAltItemKey(ore, alts);
                                if (alts.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }

        // 2. Forge OreDictionary.WILDCARD_VALUE (32767) -> 展开为具体的 meta 0 及各子物品
        if (alts.size() < InGameRecipeSource.MAX_ORE_ALTERNATIVES && inStack.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
            Item item = inStack.getItem();
            addAltItemKey(new ItemStack(item, 1, 0), alts);
            if (item.getHasSubtypes()) {
                try {
                    List<ItemStack> subs = new ArrayList<>();
                    item.getSubItems(item, null, subs);
                    for (ItemStack sub : subs) {
                        addAltItemKey(sub, alts);
                        if (alts.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                    }
                } catch (Throwable ignored) {}
            }
        }

        // 只有等级占位符允许按同级电路展开，指定型号的电路必须精确匹配。
        if (alts.size() < InGameRecipeSource.MAX_ORE_ALTERNATIVES && inStack.getItemDamage() != OreDictionary.WILDCARD_VALUE) {
            try {
                ItemData assoc = GTOreDictUnificator.getAssociation(inStack);
                boolean isConcreteCircuit = isConcreteCircuit(assoc, primaryKey.registryId);
                if (!isConcreteCircuit && assoc != null && assoc.hasValidPrefixMaterialData() && !GTOreDictUnificator.isBlacklisted(inStack)) {
                    List<ItemStack> unifiedOres = GTOreDictUnificator.getOres(assoc.mPrefix, assoc.mMaterial.mMaterial);
                    if (unifiedOres != null) {
                        for (ItemStack ore : unifiedOres) {
                            // 剔除虽在 Forge 矿辞名下但被 GT5U 忽略注册、实机投入机器无法匹配配方的跨模组物品（如匠魂锌曜钢锭）
                            if (!isGtUnifiedOreAcceptedByRecipeMap(ore, inStack, assoc)) continue;
                            addAltItemKey(ore, alts);
                            if (alts.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 4. 严格等价的 Forge OreDict 家族（dreamcraft:Circuit* 占位符、加工透镜）
        if (alts.size() < InGameRecipeSource.MAX_ORE_ALTERNATIVES && inStack.getItemDamage() != OreDictionary.WILDCARD_VALUE) {
            List<String> tags = new ArrayList<>();
            try {
                int[] ids = OreDictionary.getOreIDs(inStack);
                if (ids != null) {
                    for (int id : ids) {
                        String name = OreDictionary.getOreName(id);
                        if (name != null) tags.add(name);
                    }
                }
            } catch (Throwable ignored) {}
            if (InGameRecipeSource.isGtOreExpandableInput(primaryKey.registryId, tags)) {
                for (String tag : tags) {
                    if (!isExpandableGtOreTag(primaryKey.registryId, tag)) continue;
                    try {
                        if (!OreDictionary.doesOreNameExist(tag)) continue;
                        List<ItemStack> ores = OreDictionary.getOres(tag);
                        if (ores == null) continue;
                        for (ItemStack ore : ores) {
                            addAltItemKey(ore, alts);
                            if (alts.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }

        if (alts.isEmpty()) return null;
        if (!primaryKey.registryId.startsWith("dreamcraft:Circuit")
                && primaryKey.meta != ItemKey.WILDCARD_META
                && !alts.contains(primaryKey)) {
            alts.add(0, primaryKey);
        } else if (alts.isEmpty() || (alts.size() == 1 && alts.get(0).equals(primaryKey))) {
            return null;
        }
        if (alts.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES)
            InGameRecipeSource.reportLimit("GT item alternatives", InGameRecipeSource.MAX_ORE_ALTERNATIVES, primaryKey);
        return alts.size() > 1 ? alts : (alts.size() == 1 && !alts.get(0).equals(primaryKey) ? alts : null);
    }

    static void addAltItemKey(ItemStack stack, List<ItemKey> out) {
        if (stack == null || stack.getItem() == null) return;
        ItemKey k = ItemKeyAdapter.fromStack(stack);
        if (k != null && !k.registryId.startsWith("dreamcraft:Circuit") && !out.contains(k)) {
            out.add(k);
        }
    }

    /**
     * 校验 {@code GTOreDictUnificator.getOres} 返回的候选物品栈在实时 GT5U {@code RecipeMap} 中是否真正被接受。
     */
    private static boolean isGtUnifiedOreAcceptedByRecipeMap(ItemStack candidate, ItemStack recipeInput, ItemData recipeAssoc) {
        if (candidate == null || candidate.getItem() == null || recipeInput == null || recipeInput.getItem() == null) {
            return false;
        }
        ItemStack unifiedTarget = recipeInput;
        try {
            ItemStack u = GTOreDictUnificator.get(true, recipeInput);
            if (u != null && u.getItem() != null) {
                unifiedTarget = u;
            }
        } catch (Throwable ignored) {}
        boolean directMatch = false;
        try {
            directMatch = gregtech.api.util.GTUtility.areStacksEqual(candidate, recipeInput, true)
                    || gregtech.api.util.GTUtility.areStacksEqual(candidate, unifiedTarget, true);
        } catch (Throwable ignored) {
            directMatch = (candidate.getItem() == recipeInput.getItem()
                    && candidate.getItemDamage() == recipeInput.getItemDamage())
                    || (candidate.getItem() == unifiedTarget.getItem()
                    && candidate.getItemDamage() == unifiedTarget.getItemDamage());
        }
        boolean hasMatchingAssoc = false;
        if (recipeAssoc != null && recipeAssoc.hasValidPrefixMaterialData()) {
            try {
                ItemData candAssoc = GTOreDictUnificator.getAssociation(candidate);
                hasMatchingAssoc = candAssoc != null
                        && candAssoc.hasValidPrefixMaterialData()
                        && recipeAssoc.toString().equals(candAssoc.toString());
            } catch (Throwable ignored) {}
        }
        boolean inputEqual = false;
        try {
            inputEqual = GTOreDictUnificator.isInputStackEqual(candidate, unifiedTarget);
        } catch (Throwable ignored) {}
        return GtUnifiedInputPolicy.isUnifiedCandidateAccepted(directMatch, hasMatchingAssoc, inputEqual);
    }

    static List<String> expandGtRecipeInputCanonicalKeys(GTRecipe recipe, int inputIdx, ItemStack inStack) {
        if (inStack == null || inStack.getItem() == null) return null;
        List<String> keys = new ArrayList<>();
        String primary = InGameRecipeSource.fastCanonicalKey(inStack);
        if (primary != null && !primary.startsWith("dreamcraft:Circuit")
                && inStack.getItemDamage() != OreDictionary.WILDCARD_VALUE) {
            keys.add(primary);
        }

        if (recipe instanceof GTRecipe.GTRecipe_WithAlt) {
            GTRecipe.GTRecipe_WithAlt altRec = (GTRecipe.GTRecipe_WithAlt) recipe;
            if (altRec.mOreDictAlt != null && inputIdx >= 0 && inputIdx < altRec.mOreDictAlt.length
                    && altRec.mOreDictAlt[inputIdx] != null) {
                for (ItemStack altStack : altRec.mOreDictAlt[inputIdx]) {
                    addAltCanonicalKey(altStack, keys);
                    if (keys.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                }
            }
            if (keys.size() < InGameRecipeSource.MAX_ORE_ALTERNATIVES && altRec.mOreDictIds != null
                    && inputIdx >= 0 && inputIdx < altRec.mOreDictIds.length && altRec.mOreDictIds[inputIdx] >= 0) {
                try {
                    String oreName = OreDictionary.getOreName(altRec.mOreDictIds[inputIdx]);
                    if (oreName != null && !oreName.isEmpty() && !"Unknown".equals(oreName)
                            && OreDictionary.doesOreNameExist(oreName)) {
                        List<ItemStack> ores = OreDictionary.getOres(oreName);
                        if (ores != null) {
                            for (ItemStack ore : ores) {
                                addAltCanonicalKey(ore, keys);
                                if (keys.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }

        if (keys.size() < InGameRecipeSource.MAX_ORE_ALTERNATIVES && inStack.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
            Item item = inStack.getItem();
            addAltCanonicalKey(new ItemStack(item, 1, 0), keys);
            if (item.getHasSubtypes()) {
                try {
                    List<ItemStack> subs = new ArrayList<>();
                    item.getSubItems(item, null, subs);
                    for (ItemStack sub : subs) {
                        addAltCanonicalKey(sub, keys);
                        if (keys.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                    }
                } catch (Throwable ignored) {}
            }
        }

        if (keys.size() < InGameRecipeSource.MAX_ORE_ALTERNATIVES && inStack.getItemDamage() != OreDictionary.WILDCARD_VALUE) {
            try {
                String regForAssoc = GameData.getItemRegistry().getNameForObject(inStack.getItem());
                ItemData assoc = GTOreDictUnificator.getAssociation(inStack);
                boolean isConcreteCircuit = isConcreteCircuit(assoc, regForAssoc);
                if (!isConcreteCircuit && assoc != null && assoc.hasValidPrefixMaterialData() && !GTOreDictUnificator.isBlacklisted(inStack)) {
                    List<ItemStack> unifiedOres = GTOreDictUnificator.getOres(assoc.mPrefix, assoc.mMaterial.mMaterial);
                    if (unifiedOres != null) {
                        for (ItemStack ore : unifiedOres) {
                            // 可达性图展开同步过滤不被 GT5U 机器实际接受的跨模组矿辞成员
                            if (!isGtUnifiedOreAcceptedByRecipeMap(ore, inStack, assoc)) continue;
                            addAltCanonicalKey(ore, keys);
                            if (keys.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        if (keys.size() < InGameRecipeSource.MAX_ORE_ALTERNATIVES && inStack.getItemDamage() != OreDictionary.WILDCARD_VALUE) {
            String reg = GameData.getItemRegistry().getNameForObject(inStack.getItem());
            List<String> tags = new ArrayList<>();
            try {
                int[] ids = OreDictionary.getOreIDs(inStack);
                if (ids != null) {
                    for (int id : ids) {
                        String name = OreDictionary.getOreName(id);
                        if (name != null) tags.add(name);
                    }
                }
            } catch (Throwable ignored) {}
            if (InGameRecipeSource.isGtOreExpandableInput(reg, tags)) {
                for (String tag : tags) {
                    if (!isExpandableGtOreTag(reg, tag)) continue;
                    try {
                        if (!OreDictionary.doesOreNameExist(tag)) continue;
                        List<ItemStack> ores = OreDictionary.getOres(tag);
                        if (ores == null) continue;
                        for (ItemStack ore : ores) {
                            addAltCanonicalKey(ore, keys);
                            if (keys.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES) break;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        if (keys.isEmpty() && primary != null) keys.add(primary);
        if (keys.size() >= InGameRecipeSource.MAX_ORE_ALTERNATIVES)
            InGameRecipeSource.reportLimit("GT graph alternatives", InGameRecipeSource.MAX_ORE_ALTERNATIVES, primary);
        return keys.size() > 1 ? keys : (keys.size() == 1 && !keys.get(0).equals(primary) ? keys : null);
    }

    private static void addAltCanonicalKey(ItemStack stack, List<String> out) {
        if (stack == null || stack.getItem() == null) return;
        String ck = InGameRecipeSource.fastCanonicalKey(stack);
        if (ck != null && !ck.startsWith("dreamcraft:Circuit") && !out.contains(ck)) {
            out.add(ck);
        }
    }

    private static boolean isConcreteCircuit(ItemData association, String registryId) {
        return association != null && association.mPrefix != null
                && "circuit".equals(association.mPrefix.name())
                && (registryId == null || !registryId.startsWith("dreamcraft:Circuit"));
    }
}
