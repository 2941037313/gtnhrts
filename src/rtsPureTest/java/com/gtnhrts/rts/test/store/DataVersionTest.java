package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import java.nio.file.*;
import org.junit.jupiter.api.Test;

final class DataVersionTest {
    @Test
    void olderDataVersionRequiresMigrationAndIsNotAutoUpgraded() throws Exception {
        var fx = DataEnvelopeChecksumTest.fixture();
        DataKey key = new DataKey(DataEnvelopeChecksumTest.SOLO, DataKey.NO_DIMENSION, "queue", "legacy");
        Path target = ScopePaths.data(fx.root(), key);
        Files.createDirectories(target.getParent());
        byte[] file = EnvelopeCodec.encode(TestCodec.V1, "queue", ScopeKey.of(DataEnvelopeChecksumTest.SOLO).value(),
                new TestCodec.Doc("old", 4), "2026-12-23T15:20:00Z");
        Files.write(target, file);
        DataStoreException ex = assertThrows(DataStoreException.class,
                () -> fx.store().handle(key, new TestCodec(2)).load());
        assertEquals("RTS-DATA-007", ex.code());
        assertArrayEquals(file, Files.readAllBytes(target));
        assertEquals("RTS-DATA-006", assertThrows(DataStoreException.class,
                () -> fx.store().handle(key, new TestCodec(2)).save(new TestCodec.Doc("migrated", 4), "sha256:x")).code());
        assertArrayEquals(file, Files.readAllBytes(target));
    }
}
