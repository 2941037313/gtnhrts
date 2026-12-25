package com.gtnhrts.rts.automation.storage.fluid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import com.gtnhrts.rts.autocore.fluid.FluidDualView;
import com.gtnhrts.rts.autocore.fluid.FluidEntity;
import com.gtnhrts.rts.autocore.fluid.FluidViewMode;
import java.util.List;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.IFluidTank;
import org.junit.jupiter.api.Test;

/**
 * Real ItemStack/NBT/FluidStack compatibility is BLOCKED_MC_TEST_HARNESS in this headless JVM
 * (Item/registry initialization casts AppClassLoader to Forge LaunchClassLoader). This commit-safe
 * test checks only classpath presence without initializing Minecraft classes and pure dual view.
 */
final class FluidDualViewCompatTest {
    @Test
    void minecraftAndForgeFluidClassesArePresentButNotInitializedByThisTest() {
        assertNotNull(ItemStack.class);
        assertNotNull(IFluidTank.class);
        assertNotNull(FluidContainerBridge.class);
        assertEquals(1000L, com.gtnhrts.rts.autocore.fluid.FluidUnit.MB_PER_CELL);
    }

    @Test
    void frozenFullCellViewCannotBeLedgeredTwiceInOneProjection() {
        StorageId id = new StorageId("fluid:compat");
        FluidEntity cell = new FluidEntity(new SlotRef(id, 0), FluidContainerKind.CELL,
                ItemKey.of("ic2:cell", 0, ""), 1, FluidKey.of("water", ""), 1000L, 1000L, true,
                Confidence.OBSERVED, 0L);
        assertEquals(1, FluidDualView.project(List.of(cell), FluidViewMode.ITEM, id, 0L).size());
        assertEquals(1, FluidDualView.project(List.of(cell), FluidViewMode.FLUID, id, 0L).size());
        assertThrows(IllegalArgumentException.class, () -> FluidDualView.project(List.of(cell, cell),
                FluidViewMode.FLUID, id, 0L));
        assertTrue(FluidDualView.project(List.of(cell), FluidViewMode.ITEM, id, 0L).get(0).amount() == 1L);
    }
}
