package com.gtnhrts.world;

import com.gtnhrts.world.GtMachineInspector.OutputFaces;
import org.junit.jupiter.api.Test;

import static net.minecraftforge.common.util.ForgeDirection.*;
import static org.junit.jupiter.api.Assertions.*;

class AutoOutputFacesTest {
    @Test void bottomOutputIsDistinctFromTheFrontPanelAndUnrelatedNeighbors() {
        var pos = new BlockPos3(20, 75, 30);
        for (var side : VALID_DIRECTIONS) {
            if (OutputFaces.exports(side, DOWN, NORTH, true, false, null)) {
                assertEquals(new BlockPos3(20, 74, 30), pos.offset(side.offsetX, side.offsetY, side.offsetZ));
            } else assertNotEquals(DOWN, side);
        }
        assertFalse(OutputFaces.exports(DOWN, DOWN, NORTH, false, false, null));
        assertTrue(OutputFaces.exports(DOWN, DOWN, NORTH, false, true, null));
        assertFalse(OutputFaces.exports(NORTH, NORTH, NORTH, false, true, null));
        assertFalse(OutputFaces.exports(UNKNOWN, UNKNOWN, NORTH, true, true, null));
    }

    @Test void explicitItemTransportIsDirectionalEvenWhenTheNativeOutputPointsElsewhere() {
        assertTrue(OutputFaces.exports(DOWN, EAST, SOUTH, false, false, true));
        assertTrue(OutputFaces.exports(EAST, EAST, SOUTH, true, false, null));
        assertFalse(OutputFaces.exports(DOWN, EAST, SOUTH, true, true, null));
        assertFalse(OutputFaces.exports(DOWN, DOWN, SOUTH, false, true, false));
    }

    @Test void reservingAPotentialSideOrBottomOutputDoesNotAuthorizeOpeningItsChest() {
        for (var facing : new net.minecraftforge.common.util.ForgeDirection[]{SOUTH, DOWN}) {
            assertTrue(OutputFaces.exports(facing, facing, NORTH, false, true, null));
            assertFalse(OutputFaces.exports(facing, facing, NORTH, false, false, null));
            assertTrue(OutputFaces.exports(facing, facing, NORTH, true, false, null));
            assertFalse(OutputFaces.exports(facing, facing, NORTH, true, false, false));
        }
    }

    @Test void onlyLocalBoxTypesAreCandidates() {
        assertTrue(OutputFaces.box("ironchest.TileEntityIronChest"));
        assertTrue(OutputFaces.box("example.TileStrongbox"));
        assertTrue(OutputFaces.box("example.TileCrate"));
        assertTrue(OutputFaces.box("ganymedes01.etfuturum.tileentities.TileEntityBarrel"));
        assertFalse(OutputFaces.box("mcp.mobius.betterbarrels.common.blocks.TileEntityBarrel"));
        assertFalse(OutputFaces.box("appeng.tile.storage.TileChest"));
        assertFalse(OutputFaces.box("example.TileEntityEnderChest"));
        assertFalse(OutputFaces.box("example.TilePatternChest"));
        assertFalse(OutputFaces.box("example.TileMachine"));
        assertFalse(OutputFaces.box("mods.railcraft.common.blocks.machine.beta.TileChestVoid"));
    }
}
