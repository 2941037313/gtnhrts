package com.gtnhrts.navigation;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FlightZoneTest {
    @Test void zoneIsLocalToItsWorldAndHeightIsInclusive(@TempDir Path dir) {
        var file = dir.resolve("factory_d0.properties").toFile();
        var config = StorageAccessConfig.createIsolatedForTest(file);
        var box = FlightZone.fromGround("车间甲",new BlockPos3(10,63,6),new BlockPos3(-1,63,-2),5);
        assertEquals(68,box.top());
        assertTrue(box.contains(10,68,6));
        assertTrue(box.contains(-1,62,-2));
        assertFalse(box.contains(1,69,0));
        assertFalse(box.contains(1,61,0));
        assertFalse(box.contains(11,65,0));
        assertTrue(config.changeFlightZone(null,box));
        assertFalse(config.changeFlightZone(null,box.renamed("duplicate")));
        var reloaded = StorageAccessConfig.createIsolatedForTest(file);
        assertEquals(List.of(box),reloaded.flightZones());
        assertTrue(reloaded.getWorkAreas().isEmpty());
        assertTrue(StorageAccessConfig.createIsolatedForTest(dir.resolve("factory_d1.properties").toFile())
                .flightZones().isEmpty());
        var old = reloaded.flightZones();
        var updated = box.renamed("铸造").withEnabled(false);
        assertTrue(reloaded.changeFlightZone(box,updated));
        assertTrue(FlightZone.contains(old,0,66,0));
        var later = StorageAccessConfig.createIsolatedForTest(file);
        assertEquals(List.of(updated),later.flightZones());
        assertFalse(FlightZone.contains(later.flightZones(),0,66,0));
        assertTrue(later.changeFlightZone(updated,null));
        assertTrue(StorageAccessConfig.createIsolatedForTest(file).flightZones().isEmpty());
    }
}
