package com.gtnhrts.building.projection;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintAssemblyTest {
    private final ItemKey machine = ItemKey.of("gregtech:gt.blockmachines", 532);
    private final ItemKey plate = ItemKey.of("test:cover", 5);
    private final ItemStack stack = new ItemStack(new Item(), 1, 5);
    private final BlueprintCover input = new BlueprintCover(ForgeDirection.NORTH, stack, plate, new NBTTagCompound());
    private final BlueprintCover output = new BlueprintCover(ForgeDirection.EAST, stack, plate, new NBTTagCompound());

    @Test
    void machineAlreadyPlacedIsNotRequestedAgainWhenTwoSidesNeedTheSamePlate() {
        GhostProjection p = new GhostProjection(new BlockPos3(1, 2, 3), machine, "蓝图", 0);
        p.setup = new BlueprintSetup(1, true, false, null, null, ForgeDirection.WEST,
                Collections.emptyList(), Arrays.asList(input, output));
        assertEquals(machine, p.nextMaterial());
        assertEquals(2, p.requiredCount(plate));
        p.reconcileSetup(true, null);
        assertEquals(0, p.requiredCount(machine));
        assertNull(p.nextMaterial());
        assertTrue(p.needsBaseConfig());
        p.confirmConfiguration(null);
        assertEquals(plate, p.nextMaterial());
        assertSame(input, p.nextCover());
        p.confirmConfiguration(input);
        Map<ItemKey, Integer> remaining = new HashMap<>();
        p.addMaterials(remaining);
        assertEquals(Collections.singletonMap(plate, 1), remaining);
        assertSame(output, p.nextCover());
        assertFalse(p.setupComplete());
        p.confirmConfiguration(output);
        assertTrue(p.setupComplete());
        assertNull(p.nextMaterial());
        assertEquals(0, p.requiredCount(plate));
        p.reconcileSetup(false, null);
        assertEquals(machine, p.nextMaterial());
        assertEquals(2, p.requiredCount(plate));
        assertTrue(p.needsBaseConfig());
    }

    @Test
    void configurationOnlyConflictIsNotMistakenForTheSameOrder() {
        BlueprintCover changed = new BlueprintCover(input.side, stack, plate, new NBTTagCompound());
        changed.config.setString("filter", "BLACKLIST");
        BlueprintSetup a = new BlueprintSetup(-1, false, false, null, null, null,
                Collections.emptyList(), Collections.singletonList(input));
        BlueprintSetup b = new BlueprintSetup(-1, false, false, null, null, null,
                Collections.emptyList(), Collections.singletonList(changed));
        assertFalse(BlueprintSetup.sameSettings(a, b));
    }
}
