package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import java.nio.file.*;
import org.junit.jupiter.api.Test;

final class RebuildableCacheTest {
    @Test
    void corruptCacheIsDiscardedWithInfoAndRebuiltWithoutBackupOrBlock() throws Exception {
        var fx = DataEnvelopeChecksumTest.fixture();
        DataKey key = new DataKey(DataEnvelopeChecksumTest.SOLO, 0, "storage-cache", "d0");
        Path target = ScopePaths.data(fx.root(), key, fx.store().kinds().require(key));
        StoreHandle<TestCodec.Doc> handle = fx.store().handle(key, TestCodec.V1);
        handle.save(new TestCodec.Doc("cache", 1), null);
        Files.writeString(target, "{broken");
        assertTrue(handle.load().isEmpty());
        assertTrue(fx.sink().events().stream().anyMatch(e -> e.reasonCode().equals("RTS-DATA-001")
                && e.severity() == Severity.INFO && e.fields().get("messageKey").equals("rts.core.data.diag.cache-rebuilt")));
        assertFalse(Files.exists(target));
        assertTrue(fx.store().backups(key).isEmpty());
        String rebuilt = handle.save(new TestCodec.Doc("fresh", 2), null);
        assertNotNull(rebuilt);
        assertEquals(new TestCodec.Doc("fresh", 2), handle.load().orElseThrow());
    }
}
