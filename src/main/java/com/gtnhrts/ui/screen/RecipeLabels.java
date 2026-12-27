package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.item.ItemStack;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Saved keys identify targets, but do not store a translated label. Resolve only on the client. */
final class RecipeLabels {
    private RecipeLabels() {}

    static String name(ItemKey key) {
        return name(key, null);
    }

    static String name(ItemKey key, ItemStack icon) {
        if (key == null) return zhEn("未知物品", "Unknown item");
        if (!needsName(key)) return key.displayName;
        try {
            if (key.isFluid() || key.isSmelteryFluid()) {
                var fluid = ItemKeyAdapter.toFluidStack(key, 1);
                var label = key.isSmelteryFluid() ? ItemKeyAdapter.fromSmelteryFluid(fluid)
                        : ItemKeyAdapter.fromFluid(fluid);
                if (label != null && !needsName(label)) return label.displayName;
            }
            var stack = icon == null ? ItemKeyAdapter.toStack(key) : icon;
            String label = stack == null ? null : stack.getDisplayName();
            if (label != null && !label.isBlank()) return label;
        } catch (RuntimeException | LinkageError ignored) {
            // A saved pattern can outlive an optional mod or a particular item variant.
        }
        return key.displayName;
    }

    static boolean needsName(ItemKey key) {
        String label = key.displayName;
        if (label.isBlank() || label.equals(key.registryId) || label.equals(key.canonicalKey())) return true;
        if (key.isFluid()) return label.equals(key.getFluidName());
        if (key.isSmelteryFluid()) return label.equals(key.getSmelteryFluidName());
        return label.startsWith(key.registryId) && label.equals(key.registryId + ":" + key.meta);
    }

    static ItemKey localized(ItemKey key, ItemStack icon) {
        if (key == null) return null;
        String label = name(key, icon);
        if (label.equals(key.displayName)) return key;
        var named = new ItemKey(key.registryId, key.meta, label, key.oreTags);
        return key.remainingCraftUses < 0 ? named : named.withCraftUses(key.remainingCraftUses);
    }
}
