package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 供电工单 SQLite 是权威：删掉老 JSON 仍能读回；只有旧 JSON 时首次加载导入。 */
class PowerTicketStoreSqliteTest {

    private static PowerTicket ticket() {
        BlockPos3 sink = new BlockPos3(2, 0, 0);
        return new PowerTicket("pw-sql", "w", 0, null,
                Collections.singletonList(PowerDemand.fallback(sink, "machine", 1)), sink, 1000L);
    }

    @Test
    void sqliteIsAuthorityAfterJsonRemoved() throws Exception {
        File dir = Files.createTempDirectory("gtnhrts-pwsql").toFile();
        PowerTicketStore store = PowerTicketStore.forDirectory(dir);
        assertTrue(store.save("w", 0, Collections.singletonList(ticket())));
        assertTrue(new File(dir, "gtnhrts.db").isFile());
        File json = new File(dir, "w_d0.json");
        assertTrue(json.delete());
        List<PowerTicket> loaded = PowerTicketStore.forDirectory(dir).load("w", 0);
        assertEquals(1, loaded.size());
        assertEquals("pw-sql", loaded.get(0).id());
    }

    @Test
    void legacyJsonIsImportedOnFirstLoad() throws Exception {
        File dir = Files.createTempDirectory("gtnhrts-pwleg").toFile();
        assertTrue(PowerTicketStore.forDirectory(dir).save("w", 0, Collections.singletonList(ticket())));
        File dir2 = Files.createTempDirectory("gtnhrts-pwleg2").toFile();
        Files.copy(new File(dir, "w_d0.json").toPath(), new File(dir2, "w_d0.json").toPath());
        List<PowerTicket> loaded = PowerTicketStore.forDirectory(dir2).load("w", 0);
        assertEquals(1, loaded.size());
        assertTrue(new File(dir2, "gtnhrts.db").isFile(), "legacy json imported into SQLite on first load");
    }
}
