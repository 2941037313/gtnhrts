package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import org.junit.jupiter.api.Test;

final class SingleWriterConflictTest {
    @Test
    void staleExpectedChecksumIsRejectedWithoutOverwriting() {
        var fx = DataEnvelopeChecksumTest.fixture();
        DataKey key = new DataKey(DataEnvelopeChecksumTest.SOLO, DataKey.NO_DIMENSION, "queue", "cas");
        StoreHandle<TestCodec.Doc> first = fx.store().handle(key, TestCodec.V1);
        StoreHandle<TestCodec.Doc> second = fx.store().handle(key, TestCodec.V1);
        String initial = first.save(new TestCodec.Doc("base", 0), null);
        String changed = first.save(new TestCodec.Doc("first", 1), initial);
        assertEquals("RTS-DATA-005", assertThrows(DataStoreException.class,
                () -> second.save(new TestCodec.Doc("second", 2), initial)).code());
        assertEquals("RTS-DATA-005", assertThrows(DataStoreException.class,
                () -> second.save(new TestCodec.Doc("null", 2), null)).code());
        assertEquals(new TestCodec.Doc("first", 1), second.load().orElseThrow());
        String third = second.save(new TestCodec.Doc("merged", 3), changed);
        assertNotEquals(changed, third);
        assertEquals(new TestCodec.Doc("merged", 3), first.load().orElseThrow());
    }
}
