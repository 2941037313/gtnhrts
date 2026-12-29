package com.gtnhrts.building.construction;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 建设订单 SQLite 是权威：删掉老 JSON 后仍能读回；老 JSON 仍能首次导入。 */
class BuildOrderStoreSqliteTest {

    private static BuildOrder order(String id) {
        BuildOrder o = BuildOrder.create("w", 0, new AreaBox(0, 60, 0, 10, 70, 10), "基地", "furnace", 1, null, null);
        return o;
    }

    @Test
    void sqliteIsAuthorityAfterJsonRemoved() throws Exception {
        File dir = Files.createTempDirectory("gtnhrts-bosql").toFile();
        BuildOrderStore store = BuildOrderStore.forDirectory(dir);
        BuildOrder o = order("x");
        assertTrue(store.save("w", 0, List.of(o)));
        assertTrue(new File(dir, "gtnhrts.db").isFile(), "SQLite db created next to the legacy file");
        File json = new File(dir, "w_d0.json");
        assertTrue(json.delete(), "legacy json can be removed");

        List<BuildOrder> loaded = BuildOrderStore.forDirectory(dir).load("w", 0);
        assertEquals(1, loaded.size());
        assertEquals(o.id, loaded.get(0).id);
        assertEquals("furnace", loaded.get(0).deviceId);
    }

    @Test
    void legacyJsonIsImportedOnFirstLoad() throws Exception {
        File dir = Files.createTempDirectory("gtnhrts-bolegacy").toFile();
        BuildOrderStore store = BuildOrderStore.forDirectory(dir);
        BuildOrder o = order("y");
        assertTrue(store.save("w", 0, List.of(o)));
        // 把老 JSON 挪开再造一个只有旧 JSON、没有 db 的目录来模拟旧存档
        File dir2 = Files.createTempDirectory("gtnhrts-bolegacy2").toFile();
        Files.copy(new File(dir, "w_d0.json").toPath(), new File(dir2, "w_d0.json").toPath());
        BuildOrderStore legacy = BuildOrderStore.forDirectory(dir2);
        List<BuildOrder> loaded = legacy.load("w", 0);
        assertEquals(1, loaded.size());
        assertEquals(o.id, loaded.get(0).id);
        assertTrue(new File(dir2, "gtnhrts.db").isFile(), "first load imports legacy json into SQLite");
    }
}
