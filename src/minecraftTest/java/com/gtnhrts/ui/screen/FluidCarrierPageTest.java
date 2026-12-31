package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.FluidCarrierOrder;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FluidCarrierPageTest {
    private static class Flask extends Item implements IFluidContainerItem {
        @Override public int getCapacity(ItemStack stack) { return 64000; }
        @Override public FluidStack getFluid(ItemStack stack) { return null; }
        @Override public int fill(ItemStack stack, FluidStack resource, boolean commit) { return 0; }
        @Override public FluidStack drain(ItemStack stack, int max, boolean commit) { return null; }
        @Override public String getItemStackDisplayName(ItemStack stack) { return "Flask"; }
    }

    @Test void disabledFlaskRemainsVisibleAndIsNotDuplicatedWhenCarried() {
        var id = "gregtech:gt.Volumetric_Flask_Infinite";
        String model = id + "@0~64000";
        var order = new FluidCarrierOrder("!" + model);
        var flask = new Flask();
        var sample = new ItemStack(flask, 3, 0);
        try (var adapter = mockStatic(ItemKeyAdapter.class)) {
            adapter.when(() -> ItemKeyAdapter.flaskSample(ItemKey.of(id, 0), 64000)).thenReturn(sample);
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(flask)).thenReturn(id);
            adapter.when(() -> ItemKeyAdapter.getContainerCapacity(any())).thenReturn(64000);
            adapter.when(() -> ItemKeyAdapter.isEmptyFluidContainer(any())).thenReturn(true);
            var catalog = new FluidCarrierCatalog();
            var rows = catalog.includingSavedFlasks(order.models());
            assertEquals(List.of(model), List.copyOf(rows.keySet()));
            assertEquals(64000, rows.get(model).capacity());
            assertEquals(1, rows.get(model).icon().stackSize);
            catalog.add(sample, 0);
            assertEquals(1, rows.size());
            assertEquals(3, sample.stackSize);
        }
    }

    @Test void previewMatchesDropInBothDirections() {
        var order = new FluidCarrierOrder("a:a@0", "b:b@0", "c:c@0", "d:d@0");
        var keys = order.models();
        for (int from = 0; from < keys.size(); from++) {
            for (int to = 0; to < keys.size(); to++) {
                var drop = order.move(keys.get(from), keys.get(to)).models();
                for (int i = 0; i < keys.size(); i++) {
                    int pos = i == from ? to : i + FluidCarrierPage.shift(i, from, to);
                    assertEquals(keys.get(i), drop.get(pos));
                }
            }
        }
    }
}
