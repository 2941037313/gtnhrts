package com.gtnhrts.world;

import com.gtnewhorizon.structurelib.alignment.enumerable.ExtendedFacing;
import gregtech.api.enums.HeatingCoilLevel;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.world.MultiblockBinding.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class GtBlastFurnaceTest {
    @Test void fourUpsideDownControllersReadSharedPortsByPositionAcrossAChunkBoundary() {
        var center = new BlockPos3(14, 68, 73);
        var ports = Map.of(
                center, new MultiblockBinding.Port(ITEM_IN, 1),
                center.offset(-2, 0, 0), new MultiblockBinding.Port(ITEM_OUT, 2),
                center.offset(2, 0, 0), new MultiblockBinding.Port(ITEM_OUT, 2),
                center.offset(-1, 0, 0), new MultiblockBinding.Port(FLUID_IN, 3),
                center.offset(1, 0, 0), new MultiblockBinding.Port(FLUID_IN, 3),
                center.down(3), new MultiblockBinding.Port(FLUID_OUT, 4));
        for (int side : List.of(-1, 1)) for (int row : List.of(-2, 2)) {
            var ctrl = center.offset(side, 0, row);
            var facing = row < 0 ? ExtendedFacing.NORTH_UPSIDE_DOWN_NONE : ExtendedFacing.SOUTH_UPSIDE_DOWN_NONE;
            var front = facing.getDirection();
            var layout = GtBlastFurnace.layout(ctrl, front, facing);
            var found = GtMachineInspector.Controller.scan("EBF", 1000, layout.bounds(), pos -> {
                var port = ports.get(pos);
                return port != null && GtBlastFurnace.validPort(ctrl, front, facing, pos, port.kind()) ? port : null;
            });
            assertEquals(java.util.Set.of(center, center.down(3), center.offset(side, 0, 0), center.offset(side * 2, 0, 0)),
                    found.ports().keySet(), ctrl.toString());
        }
    }

    @Test void readsGregTechLevelInsteadOfAssumingIncreasingMetadata() {
        var cupronickel = GtBlastFurnace.coil(meta -> HeatingCoilLevel.LV, 0);
        assertEquals(0, cupronickel.tier());
        assertEquals(1801, cupronickel.heat());
        var high = GtBlastFurnace.coil(meta -> meta == 9 ? HeatingCoilLevel.LuV : HeatingCoilLevel.None, 9);
        assertEquals(5, high.tier());
        assertEquals(6301, high.heat());
        assertEquals(0, GtBlastFurnace.coil(meta -> HeatingCoilLevel.None, 14).heat());
        assertEquals(0, GtBlastFurnace.coil(meta -> { throw new IllegalArgumentException(); }, 15).heat());
    }

    @Test void structureLibOffsetsRoundTripForRotatedAndFlippedControllers() {
        var ctrl = new BlockPos3(-15, 70, 31);
        for (var front : List.of(ForgeDirection.NORTH, ForgeDirection.EAST, ForgeDirection.SOUTH, ForgeDirection.WEST)) {
            var standard = GtBlastFurnace.layout(ctrl, front, ExtendedFacing.of(front));
            assertEquals(ctrl.offset(-front.offsetX, 3, -front.offsetZ), standard.at(0, 3, 1));
            assertNull(GtBlastFurnace.layout(ctrl, front, ExtendedFacing.of(front.getOpposite())));
            for (var facing : ExtendedFacing.getAllWith(front)) {
                var layout = GtBlastFurnace.layout(ctrl, front, facing);
                assertTrue(GtBlastFurnace.validPort(ctrl, front, facing, layout.at(1, 0, 2), ITEM_IN));
                assertTrue(GtBlastFurnace.validPort(ctrl, front, facing, layout.at(-1, 3, 0), FLUID_OUT));
                assertFalse(GtBlastFurnace.validPort(ctrl, front, facing, layout.at(-1, 3, 0), ITEM_OUT));
                assertFalse(GtBlastFurnace.validPort(ctrl, front, facing, layout.at(0, 3, 1), FLUID_OUT));
                assertFalse(GtBlastFurnace.validPort(ctrl, front, facing, layout.at(2, 0, 1), FLUID_IN));
            }
        }
    }
}
