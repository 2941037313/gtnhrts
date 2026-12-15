package com.gtnhrts.production.recipe;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.ItemFluidContainer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 用实际的物品栈验证固定单元和通用流体容器的空容器类型。 */
class FluidContainerRegistrationTest {
    @Test
    void fixedCellWithAFluidInterfaceUsesItsRegisteredEmptyItem() {
        // 模拟 GT 单元。它实现了通用容器接口，但具体流体由物品编号决定，空单元是另一种物品。
        ItemFluidContainer fixed = new ItemFluidContainer(0, 0);
        ItemStack filled = new ItemStack(fixed, 1, 30013);
        ItemStack empty = new ItemStack(new Item());
        ItemStack actual = InGameRecipeSource.emptyContainerForFilling(filled, empty);
        assertNotNull(actual);
        assertSame(empty.getItem(), actual.getItem());
        assertEquals(30013, filled.getItemDamage());
    }

    @Test
    void unregisteredUniversalContainerKeepsItsOwnItemType() {
        ItemStack cell = new ItemStack(new ItemFluidContainer(0, 1000));
        ItemStack actual = InGameRecipeSource.emptyContainerForFilling(cell, null);
        assertNotNull(actual);
        assertSame(cell.getItem(), actual.getItem());
        assertNotSame(cell, actual);
    }
}
