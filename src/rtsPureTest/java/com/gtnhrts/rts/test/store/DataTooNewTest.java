package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import java.nio.file.*;
import org.junit.jupiter.api.Test;

final class DataTooNewTest {
    @Test
    void futureFormatOrDataVersionIsReadOnlyBlockedAndOriginalKept() throws Exception {
        var fx = DataEnvelopeChecksumTest.fixture();
        DataKey key = new DataKey(DataEnvelopeChecksumTest.SOLO, DataKey.NO_DIMENSION, "queue", "future");
        Path target = ScopePaths.data(fx.root(), key);
        Files.createDirectories(target.getParent());
        byte[] v2 = EnvelopeCodec.encode(new TestCodec(2), "queue", ScopeKey.of(DataEnvelopeChecksumTest.SOLO).value(),
                new TestCodec.Doc("newer", 9), "2026-12-23T15:20:00Z");
        Files.write(target, v2);
        byte[] original = Files.readAllBytes(target);
        StoreHandle<TestCodec.Doc> old = fx.store().handle(key, TestCodec.V1);
        assertEquals("RTS-DATA-002", assertThrows(DataStoreException.class, old::load).code());
        assertEquals("RTS-DATA-006", assertThrows(DataStoreException.class,
                () -> old.save(new TestCodec.Doc("downgrade", 1), null)).code());
        assertArrayEquals(original, Files.readAllBytes(target));

        DataKey format = new DataKey(DataEnvelopeChecksumTest.SOLO, DataKey.NO_DIMENSION, "queue", "format2");
        Path formatPath = ScopePaths.data(fx.root(), format);
        byte[] normal = EnvelopeCodec.encode(TestCodec.V1, "queue", ScopeKey.of(DataEnvelopeChecksumTest.SOLO).value(),
                new TestCodec.Doc("x", 1), "2026-12-23T15:20:00Z");
        byte[] format2 = new String(normal, java.nio.charset.StandardCharsets.UTF_8)
                .replace("\"formatVersion\":1", "\"formatVersion\":2").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(formatPath, format2);
        assertEquals("RTS-DATA-002", assertThrows(DataStoreException.class,
                () -> fx.store().handle(format, TestCodec.V1).load()).code());
        assertArrayEquals(format2, Files.readAllBytes(formatPath));
    }
}
