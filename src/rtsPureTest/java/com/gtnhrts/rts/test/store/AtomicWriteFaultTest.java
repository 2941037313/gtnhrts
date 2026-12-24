package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import java.nio.file.*;
import org.junit.jupiter.api.Test;

final class AtomicWriteFaultTest {
    @Test
    void failedMoveKeepsOldTargetCleansTempAndRetrySucceeds() throws Exception {
        var fx = DataEnvelopeChecksumTest.fixture();
        DataKey key = new DataKey(DataEnvelopeChecksumTest.SOLO, DataKey.NO_DIMENSION, "queue", "atomic");
        Path target = ScopePaths.data(fx.root(), key);
        StoreHandle<TestCodec.Doc> handle = fx.store().handle(key, TestCodec.V1);
        String first = handle.save(new TestCodec.Doc("one", 1), null);
        byte[] original = Files.readAllBytes(target);
        fx.files().failMoveOnce = true;
        DataStoreException ex = assertThrows(DataStoreException.class,
                () -> handle.save(new TestCodec.Doc("two", 2), first));
        assertEquals("RTS-DATA-004", ex.code());
        assertArrayEquals(original, Files.readAllBytes(target));
        try (var stream = Files.list(target.getParent())) {
            assertEquals(0L, stream.filter(p -> p.getFileName().toString().contains(".tmp-")).count());
        }
        assertEquals(new TestCodec.Doc("one", 1), handle.load().orElseThrow());
        String second = handle.save(new TestCodec.Doc("two", 2), first);
        assertNotEquals(first, second);
        assertEquals(new TestCodec.Doc("two", 2), handle.load().orElseThrow());
        fx.files().failForceOnce = true;
        assertEquals("RTS-DATA-004", assertThrows(DataStoreException.class,
                () -> handle.save(new TestCodec.Doc("three", 3), second)).code());
        assertEquals(new TestCodec.Doc("two", 2), handle.load().orElseThrow());
    }
}
