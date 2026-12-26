package com.gtnhrts.production.recipe;

import gregtech.api.recipe.RecipeMap;
import gregtech.api.util.GTRecipe;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

import java.io.IOException;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Only tags declared by exact mod recipes are identities. Never deserialize data supplied by a saved key. */
final class ExactRecipeTags {
    static final String PREFIX = "#nbt=";
    private static final Map<Item, Map<Integer, Map<NBTTagCompound, String>>> variants = new ConcurrentHashMap<>();
    private static final Map<String, NBTTagCompound> knownTags = new ConcurrentHashMap<>();
    private static volatile boolean initialized;

    static synchronized void initialize() {
        if (initialized) return;
        for (RecipeMap<?> map : RecipeMap.ALL_RECIPE_MAPS.values()) {
            if (map == null || map.unlocalizedName == null || GtRecipeReader.skipsMap(map.unlocalizedName)) continue;
            for (GTRecipe recipe : map.getAllRecipes()) {
                if (recipe == null || !recipe.isNBTSensitive || !recipe.mEnabled || recipe.mHidden || recipe.mFakeRecipe) continue;
                register(recipe.mInputs);
                register(recipe.mOutputs);
            }
        }
        initialized = true;
    }

    static boolean isSignificantTag(NBTTagCompound tag) {
        return tag != null && !tag.hasNoTags();
    }

    static boolean register(ItemStack... stacks) {
        if (stacks == null) return true;
        for (ItemStack stack : stacks) {
            if (stack == null || stack.getItem() == null || !stack.hasTagCompound()
                    || !isSignificantTag(stack.getTagCompound())) continue;
            if (stack.getItemDamage() == ItemKey.WILDCARD_META) return false;
            Map<NBTTagCompound, String> tags = variants.computeIfAbsent(stack.getItem(), k -> new ConcurrentHashMap<>())
                    .computeIfAbsent(stack.getItemDamage(), k -> new ConcurrentHashMap<>());
            if (tags.containsKey(stack.getTagCompound())) continue;
            NBTTagCompound tag = (NBTTagCompound) stack.getTagCompound().copy();
            try {
                byte[] data = CompressedStreamTools.compress(tag);
                if (data.length > 8192) return false;
                String suffix = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(data);
                knownTags.putIfAbsent(suffix, tag);
                tags.putIfAbsent(tag, suffix);
            } catch (IOException | RuntimeException invalid) {
                return false;
            }
        }
        return true;
    }

    static String suffix(ItemStack stack) {
        if (stack == null || !stack.hasTagCompound() || stack.getItem() == null
                || !isSignificantTag(stack.getTagCompound())) return "";
        Map<Integer, Map<NBTTagCompound, String>> byMeta = variants.get(stack.getItem());
        if (byMeta == null) return "";
        Map<NBTTagCompound, String> tags = byMeta.get(stack.getItemDamage());
        return tags == null ? "" : tags.getOrDefault(stack.getTagCompound(), "");
    }

    static boolean restore(ItemStack stack, String suffix) {
        NBTTagCompound tag = knownTags.get(suffix);
        if (tag == null) return false;
        stack.setTagCompound((NBTTagCompound) tag.copy());
        return suffix.equals(suffix(stack));
    }
}
