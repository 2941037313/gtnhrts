package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.RecoveryAction;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import java.nio.file.*;
import org.junit.jupiter.api.Test;

final class QuarantinePolicyTest {
    @Test
    void corruptQueueIsQuarantinedBlockedUntilExplicitRebuild() throws Exception {
        var fx = DataEnvelopeChecksumTest.fixture();
        DataKey key = new DataKey(DataEnvelopeChecksumTest.SOLO, DataKey.NO_DIMENSION, "queue", "main");
        Path target = ScopePaths.data(fx.root(), key);
        StoreHandle<TestCodec.Doc> handle = fx.store().handle(key, TestCodec.V1);
        String checksum = handle.save(new TestCodec.Doc("good", 1), null);
        byte[] good = Files.readAllBytes(target);
        Files.write(target, new String(good, java.nio.charset.StandardCharsets.UTF_8).replace("\"count\":1", "\"count\":8")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] bad = Files.readAllBytes(target);
        assertEquals("RTS-DATA-001", assertThrows(DataStoreException.class, handle::load).code());
        assertEquals("RTS-DATA-006", assertThrows(DataStoreException.class,
                () -> handle.save(new TestCodec.Doc("blocked", 2), checksum)).code());
        assertArrayEquals(bad, Files.readAllBytes(target));
        long quarantineCount;
        try (var stream = Files.walk(fx.root().directory().resolve("quarantine"))) {
            quarantineCount = stream.filter(Files::isRegularFile).count();
        }
        assertEquals(1L, quarantineCount);
        assertTrue(fx.store().recover(key, RecoveryAction.REBUILD_FROM_DEFAULT, null).accepted());
        String rebuilt = handle.save(new TestCodec.Doc("rebuilt", 3), null);
        assertEquals(new TestCodec.Doc("rebuilt", 3), handle.load().orElseThrow());
        assertNotNull(rebuilt);
        try (var stream = Files.walk(fx.root().directory().resolve("quarantine"))) {
            assertEquals(1L, stream.filter(Files::isRegularFile).count());
        }
    }
}
