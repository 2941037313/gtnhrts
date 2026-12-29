package com.gtnhrts.building.maintenance;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 维护监视 SQLite 权威：删老 JSON 仍可读；旧 JSON 首读导入。 */
class StationWatchStoreSqliteTest {

    private static StationWatch watch() {
        StationWatch w = new StationWatch("watch-sql", "w", 0, new BlockPos3(10, 64, -3),
                "GT_MULTIBLOCK", "gt.recipe.blastfurnace", "工业高炉",
                WatchSource.BUILT_BY_ORDER, "order-42");
        w.metaTileId = 170;
        w.tier = 5;
        w.enabled = true;
        return w;
    }

    @Test
    void sqliteIsAuthorityAfterJsonRemoved() throws Exception {
        File dir = Files.createTempDirectory("gtnhrts-sw-sql").toFile();
        StationWatchStore store = StationWatchStore.forDirectory(dir);
        assertTrue(store.save("w", 0, Collections.singletonList(watch())));
        assertTrue(new File(dir, "gtnhrts.db").isFile());
        assertTrue(new File(dir, "w_d0.json").delete());
        List<StationWatch> loaded = StationWatchStore.forDirectory(dir).load("w", 0);
        assertEquals(1, loaded.size());
        assertEquals("watch-sql", loaded.get(0).id);
    }

    @Test
    void legacyJsonIsImportedOnFirstLoad() throws Exception {
        File dir = Files.createTempDirectory("gtnhrts-sw-leg").toFile();
        assertTrue(StationWatchStore.forDirectory(dir).save("w", 0, Collections.singletonList(watch())));
        File dir2 = Files.createTempDirectory("gtnhrts-sw-leg2").toFile();
        Files.copy(new File(dir, "w_d0.json").toPath(), new File(dir2, "w_d0.json").toPath());
        List<StationWatch> loaded = StationWatchStore.forDirectory(dir2).load("w", 0);
        assertEquals(1, loaded.size());
        assertTrue(new File(dir2, "gtnhrts.db").isFile());
    }
}
