package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class FailClosedStoreTest {
    @Test
    void failedClosedTasksRequireVerifiedBackupRestore() throws Exception {
        var fx = DataEnvelopeChecksumTest.fixture();
        ScopeId player = DataEnvelopeChecksumTest.SOLO.player(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        DataKey key = new DataKey(player, DataKey.NO_DIMENSION, "tasks", "main");
        Path target = ScopePaths.data(fx.root(), key);
        StoreHandle<TestCodec.Doc> handle = fx.store().handle(key, TestCodec.V1);
        String c1 = handle.save(new TestCodec.Doc("v1", 1), null);
        String c2 = handle.save(new TestCodec.Doc("v2", 2), c1);
        assertEquals(1, fx.store().backups(key).size());
        byte[] v2 = Files.readAllBytes(target);
        Files.write(target, new String(v2, StandardCharsets.UTF_8).replace("\"count\":2", "\"count\":9")
                .getBytes(StandardCharsets.UTF_8));
        byte[] corrupt = Files.readAllBytes(target);
        assertEquals("RTS-DATA-001", assertThrows(DataStoreException.class, handle::load).code());
        assertEquals("RTS-DATA-006", assertThrows(DataStoreException.class,
                () -> handle.save(new TestCodec.Doc("v3", 3), c2)).code());
        Backup good = fx.store().backups(key).get(0);
        Backup bad = new Backup(good.file(), "0".repeat(64), good.dataVersion(), good.createdAt(), "tampered");
        RecoveryResult refused = fx.store().recover(key, RecoveryAction.RESTORE_BACKUP, bad);
        assertFalse(refused.accepted());
        assertEquals("RTS-DATA-004", refused.code());
        assertArrayEquals(corrupt, Files.readAllBytes(target));
        assertTrue(fx.store().recover(key, RecoveryAction.RESTORE_BACKUP, good).accepted());
        assertEquals(new TestCodec.Doc("v1", 1), handle.load().orElseThrow());
        assertTrue(fx.store().recover(key, RecoveryAction.KEEP_READONLY, null).accepted());
    }
}
