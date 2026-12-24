package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import java.nio.file.*;
import org.junit.jupiter.api.Test;

final class BackupFailureTest {
    @Test
    void backupWriteOrForceFailureAbortsOverwriteWithoutChangingTarget() throws Exception {
        var fx = DataEnvelopeChecksumTest.fixture();
        DataKey key = new DataKey(DataEnvelopeChecksumTest.SOLO, DataKey.NO_DIMENSION, "queue", "backup");
        Path target = ScopePaths.data(fx.root(), key);
        StoreHandle<TestCodec.Doc> handle = fx.store().handle(key, TestCodec.V1);
        String first = handle.save(new TestCodec.Doc("v1", 1), null);
        byte[] original = Files.readAllBytes(target);
        fx.files().failBackupWrite = true;
        assertEquals("RTS-DATA-004", assertThrows(DataStoreException.class,
                () -> handle.save(new TestCodec.Doc("v2", 2), first)).code());
        assertArrayEquals(original, Files.readAllBytes(target));
        fx.files().failBackupWrite = false;
        fx.files().failBackupForce = true;
        assertEquals("RTS-DATA-004", assertThrows(DataStoreException.class,
                () -> handle.save(new TestCodec.Doc("v2", 2), first)).code());
        assertArrayEquals(original, Files.readAllBytes(target));
        fx.files().failBackupForce = false;
        assertEquals(new TestCodec.Doc("v1", 1), handle.load().orElseThrow());
        String second = handle.save(new TestCodec.Doc("v2", 2), first);
        assertNotEquals(first, second);
        assertEquals(1, fx.store().backups(key).size());
    }
}
