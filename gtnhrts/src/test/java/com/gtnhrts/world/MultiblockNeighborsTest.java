package com.gtnhrts.world;

import org.junit.jupiter.api.Test;
import java.util.Set;

import static com.gtnhrts.world.MultiblockNeighbors.BlastFrame.*;
import static org.junit.jupiter.api.Assertions.*;

class MultiblockNeighborsTest {
    private final BlockPos3 furnace = new BlockPos3(0, 64, 0);
    private final BlockPos3 neighbor = new BlockPos3(2, 64, 0);
    private final MultiblockNeighbors neighbors = new MultiblockNeighbors();

    private int[] bounds(BlockPos3 pos) {
        return GtMachineInspector.MultiblockEnvelopePolicy.computeEnvelopeBounds(
                pos.x, pos.y, pos.z, 0, 1, "MTEElectricBlastFurnace", "gt.recipe.blastfurnace");
    }

    @Test
    void incompleteBlastFurnaceOnlyFillsMissingPortTypesOnValidLayers() {
        assertTrue(GtMachineInspector.MultiblockEnvelopePolicy.scanPort(true, true, true));
        assertFalse(GtMachineInspector.MultiblockEnvelopePolicy.scanPort(true, true, false));
        assertFalse(GtMachineInspector.MultiblockEnvelopePolicy.scanPort(true, false, true));
        assertTrue(GtMachineInspector.MultiblockEnvelopePolicy.blastPortLayer(0, false));
        assertTrue(GtMachineInspector.MultiblockEnvelopePolicy.blastPortLayer(3, true));
        assertFalse(GtMachineInspector.MultiblockEnvelopePolicy.blastPortLayer(3, false));
        assertFalse(GtMachineInspector.MultiblockEnvelopePolicy.blastPortLayer(1, true));
    }

    @Test
    void confirmedNeighborsBusWinsEvenWhenCloserToUsThanToItsOwner() {
        BlockPos3 bus = new BlockPos3(0, 64, 1);
        neighbors.add(neighbor, bounds(neighbor), Set.of(bus), true);
        assertTrue(neighbors.conflicts(furnace, bus, true, INCOMPLETE));
        assertFalse(neighbors.conflicts(furnace, new BlockPos3(0, 64, 2), true, INCOMPLETE));
    }

    @Test
    void neitherFurnaceGuessesTheSharedWallBusWhenUnsynced() {
        BlockPos3 wall = new BlockPos3(1, 64, 1);
        neighbors.add(neighbor, bounds(neighbor), Set.of(), true);
        assertTrue(neighbors.conflicts(furnace, wall, true, INCOMPLETE));
        MultiblockNeighbors reverse = new MultiblockNeighbors();
        reverse.add(furnace, bounds(furnace), Set.of(), true);
        assertTrue(reverse.conflicts(neighbor, wall, true, INCOMPLETE));
        assertFalse(neighbors.conflicts(furnace, wall, false, INCOMPLETE));
        assertFalse(neighbors.conflicts(furnace, new BlockPos3(1, 64, -1), true, INCOMPLETE));
    }

    @Test
    void aVerifiedFrameMayUseTheSameBusOnBothSidesOfTheWall() {
        BlockPos3 wall = new BlockPos3(1, 64, 1);
        neighbors.add(neighbor, bounds(neighbor), Set.of(), true);
        assertFalse(neighbors.conflicts(furnace, wall, true, VERIFIED));
        assertTrue(neighbors.conflicts(furnace, wall, true, INCOMPLETE));
        assertTrue(neighbors.conflicts(furnace, wall, true, NOT_BLAST_FURNACE));
        assertTrue(neighbors.conflicts(furnace, new BlockPos3(2, 64, 2), false, VERIFIED));
    }

    @Test
    void evenAVerifiedFurnaceCannotTakeABoundPortOrShareWithOtherMachineTypes() {
        BlockPos3 wall = new BlockPos3(1, 64, 1);
        neighbors.add(neighbor, bounds(neighbor), Set.of(wall), true);
        assertTrue(neighbors.conflicts(furnace, wall, true, VERIFIED));
        var different = new MultiblockNeighbors();
        different.add(neighbor, bounds(neighbor), Set.of(), false);
        assertTrue(different.conflicts(furnace, wall, true, VERIFIED));
    }

    @Test
    void singleMachineKeepsItsPortsAndDirectBindingsDoNotEnterFallback() {
        assertFalse(neighbors.conflicts(furnace, new BlockPos3(1, 64, 1), true, INCOMPLETE));
        assertFalse(GtMachineInspector.MultiblockEnvelopePolicy.shouldCollectHatchesViaBfs(true));
        neighbors.add(neighbor, bounds(neighbor), Set.of(), true);
        assertTrue(neighbors.conflicts(furnace, new BlockPos3(2, 64, 1), true, INCOMPLETE));
    }
}
