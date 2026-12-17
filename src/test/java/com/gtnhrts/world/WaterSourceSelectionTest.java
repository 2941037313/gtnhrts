package com.gtnhrts.world;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WaterSourceSelectionTest {
    private final WorldStation planned = tank(0);
    private final WorldStation other = tank(1);
    private final WorldStation unknown = tank(2);

    private static WorldStation tank(int x) {
        return WorldStation.storage(new BlockPos3(x, 63, -1), "tank")
                .withExtraTag("gtnhrts:water_source").withExtraTag("gtnhrts:fill_water_with/minecraft:bucket");
    }

    @Test
    void livePlannedPositionWorksEvenWhileTheStationIndexIsEmpty() {
        assertSame(planned, WaterSourceSelection.choose(planned, () -> fail("unnecessary index read"),
                Set.of(), 1, station -> 1));
    }

    @Test
    void unavailableOrPreviouslyTriedSourceCannotBeSelectedAgain() {
        assertSame(other, WaterSourceSelection.choose(planned, () -> List.of(planned, other), Set.of(),
                1, station -> station == planned ? WaterSourceSelection.UNAVAILABLE : 1));
        assertNull(WaterSourceSelection.choose(planned, () -> List.of(planned, other),
                Set.of(planned.pos, other.pos), 1, station -> fail("already tried")));
    }

    @Test
    void fullBatchBeatsPartialAndActualWaterBeatsUnknown() {
        assertSame(other, WaterSourceSelection.choose(planned, () -> List.of(unknown, other),
                Set.of(), 3, station -> station == other ? 3 : 1));
        assertSame(planned, WaterSourceSelection.choose(planned, () -> List.of(unknown),
                Set.of(), 3, station -> station == planned ? 1 : WaterSourceSelection.UNKNOWN));
        assertSame(unknown, WaterSourceSelection.choose(null, () -> List.of(unknown),
                Set.of(), 1, station -> WaterSourceSelection.UNKNOWN));
    }

    @Test
    void dryTankStaysStorageAndOnlyLosesItsWaterCapabilitiesInTheSnapshot() {
        WorldStation snapshot = planned.withExtraTag("other").withoutWaterSource();
        assertEquals(StationType.STORAGE, snapshot.type);
        assertEquals(List.of("other"), snapshot.extraMachineIds);
        assertFalse(snapshot.supportsMachine("gtnhrts:water_source", 0));
        assertTrue(planned.supportsMachine("gtnhrts:water_source", 0));
    }
}
