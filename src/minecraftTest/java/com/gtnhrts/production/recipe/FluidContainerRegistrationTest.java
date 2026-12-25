package com.gtnhrts.production.recipe;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.ItemFluidContainer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 用实际的物品栈验证固定单元和通用流体容器的空容器类型。 */
class FluidContainerRegistrationTest {
    @Test
    void probingAnEmptyCellCannotChangeItsStackabilityOnTheServer() {
        var cell = new ItemFluidContainer(0, 1000) {
            @Override public net.minecraftforge.fluids.FluidStack getFluid(ItemStack stack) {
                if (!stack.hasTagCompound()) stack.setTagCompound(new net.minecraft.nbt.NBTTagCompound());
                return null;
            }
        };
        var empty = new ItemStack(cell, 4);
        assertNull(ItemKeyAdapter.getContainedFluid(empty));
        assertTrue(ItemKeyAdapter.isEmptyFluidContainer(empty));
        assertFalse(empty.hasTagCompound());
        assertEquals(4, empty.stackSize);
    }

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

    @Test
    void onlyFixedCellsFallBackToTheRegisteredFluid() {
        // 只替换需要完整游戏启动的注册表查询，容量和 NBT 依然由真实 Forge 物品栈处理。
        ItemStack fixed = new ItemStack(new ItemFluidContainer(0, 0), 1, 30013);
        ItemStack universal = new ItemStack(new ItemFluidContainer(0, 1000));
        java.util.List<ItemStack> lookups = new java.util.ArrayList<>();
        for (ItemStack stack : new ItemStack[]{fixed, universal}) {
            ItemKeyAdapter.readContainedFluid(stack, candidate -> {
                lookups.add(candidate);
                return null;
            });
        }
        assertEquals(java.util.List.of(fixed), lookups);
    }
}
