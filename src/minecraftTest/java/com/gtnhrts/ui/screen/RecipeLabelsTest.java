package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RecipeLabelsTest {
    @Test void restoresThePatternTargetLabelWithoutChangingItsIdentityTagsOrToolLife() {
        var raw = ItemKey.fromCanonicalKey("gregtech:gt.metaitem.01@23001");
        assertTrue(RecipeLabels.needsName(raw));
        var key = new ItemKey(raw.registryId, raw.meta, raw.displayName, Set.of("dustStainlessSteel"))
                .withCraftUses(8);
        var icon = new ItemStack(new Item(), 1, raw.meta);
        icon.setStackDisplayName("不锈钢粉");
        var named = RecipeLabels.localized(key, icon);
        assertEquals(key, named);
        assertEquals(key.canonicalKey(), named.canonicalKey());
        assertEquals(key.oreTags, named.oreTags);
        assertEquals(8, named.remainingCraftUses);
        assertEquals("不锈钢粉", named.displayName);
        assertFalse(RecipeLabels.needsName(named));
        icon.setStackDisplayName("unrelated");
        assertSame(named, RecipeLabels.localized(named, icon));
    }

    @Test void usesTheFluidNameInsteadOfTheDisplayItemsNameAndKeepsSmelteryTransportSeparate() {
        var gas = ItemKey.fluid("oxygen");
        var molten = ItemKey.smelteryFluid("iron");
        var icon = new ItemStack(new Item());
        icon.setStackDisplayName("液体显示器");
        var a = Mockito.mock(FluidStack.class);
        var b = Mockito.mock(FluidStack.class);
        try (var adapter = Mockito.mockStatic(ItemKeyAdapter.class)) {
            adapter.when(() -> ItemKeyAdapter.toFluidStack(gas, 1)).thenReturn(a);
            adapter.when(() -> ItemKeyAdapter.toFluidStack(molten, 1)).thenReturn(b);
            adapter.when(() -> ItemKeyAdapter.fromFluid(a)).thenReturn(ItemKey.fluid("oxygen", "氧气"));
            adapter.when(() -> ItemKeyAdapter.fromSmelteryFluid(b))
                    .thenReturn(ItemKey.smelteryFluid("iron", "熔融铁 [冶炼炉]"));
            assertEquals("氧气", RecipeLabels.name(gas, icon));
            assertEquals("熔融铁 [冶炼炉]", RecipeLabels.name(molten));
            assertTrue(RecipeLabels.localized(molten, icon).isSmelteryFluid());
        }
    }

    @Test void aMissingOptionalItemFallsBackToItsSavedKey() {
        var unknown = ItemKey.of("test:uninstalled", 12);
        try (var adapter = Mockito.mockStatic(ItemKeyAdapter.class)) {
            adapter.when(() -> ItemKeyAdapter.toStack(unknown)).thenThrow(NoClassDefFoundError.class);
            assertEquals(unknown.displayName, RecipeLabels.name(unknown));
            assertSame(unknown, RecipeLabels.localized(unknown, null));
        }
    }
}
