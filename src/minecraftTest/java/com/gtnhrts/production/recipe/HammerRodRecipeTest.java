package com.gtnhrts.production.recipe;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 直接核对索引与可达性过滤器读取的物品栈，只替换需要 GT 启动后才能访问的矿辞关联表。 */
class HammerRodRecipeTest {
    private static final String HAMMER = "gt.recipe.hammer";
    private final Item rods = new Item();

    private ItemStack stack(int meta, int amount) {
        return new ItemStack(rods, amount, meta);
    }

    private String material(ItemStack stack, String prefix) {
        if (stack.getItem() != rods) return null;
        return switch (stack.getItemDamage()) {
            case 1 -> prefix.equals("stick") ? "Iron" : null;
            case 2 -> prefix.equals("stickLong") ? "Iron" : null;
            case 3 -> prefix.equals("stick") ? "Steel" : null;
            case 4 -> prefix.equals("stickLong") ? "Steel" : null;
            case 5 -> prefix.equals("dust") ? "Iron" : null;
            default -> null;
        };
    }

    private boolean accepts(String machine, ItemStack input, ItemStack output) {
        return GtRecipeReader.isLongRodPair(machine, new ItemStack[]{input}, new ItemStack[]{output}, this::material);
    }

    @Test
    void hammerCombinesOnlyTwoMatchingShortRods() {
        assertTrue(accepts(HAMMER, stack(1, 2), stack(2, 1)));
        assertTrue(accepts(HAMMER, stack(3, 2), stack(4, 1)));
        assertFalse(accepts(HAMMER, stack(1, 2), stack(4, 1)));
        assertFalse(accepts(HAMMER, stack(1, 1), stack(2, 1)));
        assertFalse(accepts(HAMMER, stack(1, 2), stack(2, 2)));
        assertFalse(accepts(HAMMER, stack(2, 2), stack(1, 1)));
        assertFalse(accepts(HAMMER, stack(1, 2), stack(5, 1)));
        assertFalse(accepts(HAMMER, stack(6, 2), stack(7, 1)));
        assertFalse(accepts("gt.recipe.macerator", stack(1, 2), stack(2, 1)));
        assertFalse(GtRecipeReader.isLongRodPair(HAMMER, new ItemStack[]{stack(1, 2), stack(3, 1)},
                new ItemStack[]{stack(2, 1)}, this::material));
        assertFalse(GtRecipeReader.isLongRodPair(HAMMER, new ItemStack[]{stack(1, 2)},
                new ItemStack[]{stack(2, 1), stack(5, 1)}, this::material));
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("stick"));
        assertTrue(InGameRecipeSource.isFabricatedGtPrefix("stickLong"));
    }
}
