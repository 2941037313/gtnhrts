package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import java.nio.file.*;
import org.junit.jupiter.api.Test;

final class DataStoreCorruptTest {
    @Test
    void tamperedPayloadIsQuarantinedBlockedAndNeverOverwritten() throws Exception {
        var fx = DataEnvelopeChecksumTest.fixture();
        DataKey key = new DataKey(DataEnvelopeChecksumTest.SOLO, DataKey.NO_DIMENSION, "queue", "main");
        Path target = ScopePaths.data(fx.root(), key);
        StoreHandle<TestCodec.Doc> handle = fx.store().handle(key, TestCodec.V1);
        String checksum = handle.save(new TestCodec.Doc("ok", 1), null);
        String valid = Files.readString(target);
        String bad = valid.replace("\"count\":1", "\"count\":2");
        Files.writeString(target, bad);
        assertEquals("RTS-DATA-001", assertThrows(DataStoreException.class, handle::load).code());
        assertEquals("RTS-DATA-006", assertThrows(DataStoreException.class,
                () -> handle.save(new TestCodec.Doc("new", 3), checksum)).code());
        assertEquals(bad, Files.readString(target));
        try (var stream = Files.walk(fx.root().directory().resolve("quarantine"))) {
            assertEquals(1L, stream.filter(Files::isRegularFile).count());
        }
        assertTrue(fx.sink().count("RTS-DATA-001") >= 1);
    }
}
