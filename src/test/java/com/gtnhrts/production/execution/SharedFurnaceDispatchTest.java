package com.gtnhrts.production.execution;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SharedFurnaceDispatchTest {
    private final BlockPos3 wall = new BlockPos3(1, 64, 0);
    private final Set<BlockPos3> occupied = new HashSet<>();

    private WorldStation furnace(int x, int sharedPort) {
        BlockPos3 controller = new BlockPos3(x, 64, 0);
        return WorldStation.gtMultiblock(controller, "gt.recipe.blastfurnace", "EBF", 3, 1000,
                2801, false, List.of(),
                List.of(sharedPort == 0 ? wall : controller.offset(0, 0, 1)),
                List.of(sharedPort == 1 ? wall : controller.offset(0, 0, 2)),
                List.of(sharedPort == 2 ? wall : controller.offset(x == 0 ? -1 : 1, 0, 0)),
                List.of(sharedPort == 3 ? wall : controller.offset(x == 0 ? -1 : 1, 0, 2)));
    }

    @Test
    void aSharedItemOrFluidPortRemainsReservedUntilCollection() {
        for (int port = 0; port < 4; port++) {
            WorldStation other = furnace(2, port);
            MachineDispatch.reservePorts(furnace(0, port), occupied);
            assertTrue(MachineDispatch.usesOccupiedPort(other, occupied));
            occupied.clear();
            assertFalse(MachineDispatch.usesOccupiedPort(other, occupied));
        }
    }

    @Test
    void sharingTheWallAloneDoesNotSerializeIndependentFurnaces() {
        MachineDispatch.reservePorts(furnace(0, -1), occupied);
        assertFalse(MachineDispatch.usesOccupiedPort(furnace(2, -1), occupied));
    }
}
