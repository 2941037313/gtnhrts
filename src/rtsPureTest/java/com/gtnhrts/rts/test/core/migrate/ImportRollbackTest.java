package com.gtnhrts.rts.test.core.migrate;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.migrate.*;
import org.junit.jupiter.api.Test;

final class ImportRollbackTest {
    @Test
    void failureInLaterImporterRollsBackAllKeysCreatedIncludingItsOwnPartialWrites() throws Exception {
        var fx = new ImportDryRunTest.Fixture();
        fx.seed("legacy", "stable-source");
        DataKey existing = new DataKey(fx.target, DataKey.NO_DIMENSION, "routes", "owned");
        fx.store.handle(existing, ImportDryRunTest.STRINGS).save("user-data", null);
        fx.registry.register(new ImportDryRunTest.Scripted(ImportKind.QUEUE, "q").docs("first=one"));
        var failing = (ImportDryRunTest.Scripted) new ImportDryRunTest.Scripted(ImportKind.PIN, "p").docs("partial=two");
        failing.throwAfterWrites = true;
        fx.registry.register(failing);
        fx.framework.discover(fx.root);
        ImportDecision dry = fx.decision("rollback-fail", ImportMode.DRY_RUN, ImportKind.QUEUE, ImportKind.PIN);
        ImportReport dryReport = fx.framework.dryRun("rollback-fail", dry);
        ImportReport result = fx.framework.apply(new ImportDecision("rollback-fail", ImportMode.APPLY, dry.kinds(),
                dry.onConflict(), dry.targetScope(), dryReport.dryRunDigest(), true));
        assertFalse(result.applyAllowed());
        assertEquals(1, result.rejected().get(ImportKind.PIN));
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-DATA-006") && d.severity() == Severity.ERROR));
        assertTrue(fx.store.handle(new DataKey(fx.target, DataKey.NO_DIMENSION, "routes", "first"), ImportDryRunTest.STRINGS).load().isEmpty());
        assertTrue(fx.store.handle(new DataKey(fx.target, DataKey.NO_DIMENSION, "routes", "partial"), ImportDryRunTest.STRINGS).load().isEmpty());
        assertEquals("user-data", fx.store.handle(existing, ImportDryRunTest.STRINGS).load().orElseThrow());
        assertEquals("stable-source", new String(fx.files.readAllBytes(fx.root.resolve("legacy")), java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(fx.backups.manifest("rollback-fail").contains("\"files\""));
    }
    @Test
    void explicitRollbackClearsOnlyNewKeysAndLeavesBackupAndSourceIntact() throws Exception {
        var fx = new ImportDryRunTest.Fixture();
        fx.seed("legacy", "source-bytes");
        fx.registry.register(new ImportDryRunTest.Scripted(ImportKind.QUEUE, "q").docs("fresh=value"));
        fx.framework.discover(fx.root);
        ImportDecision dry = fx.decision("rollback-ok", ImportMode.DRY_RUN, ImportKind.QUEUE);
        ImportReport dryReport = fx.framework.dryRun("rollback-ok", dry);
        ImportReport applied = fx.framework.apply(new ImportDecision("rollback-ok", ImportMode.APPLY, dry.kinds(),
                dry.onConflict(), dry.targetScope(), dryReport.dryRunDigest(), true));
        assertTrue(applied.applyAllowed());
        DataKey fresh = new DataKey(fx.target, DataKey.NO_DIMENSION, "routes", "fresh");
        assertEquals("value", fx.store.handle(fresh, ImportDryRunTest.STRINGS).load().orElseThrow());
        String backupFile = fx.backups.manifest("rollback-ok");
        assertTrue(backupFile.contains(dryReport.sources().get(0).sha256()));
        ImportReport rolled = fx.framework.rollback("rollback-ok");
        assertTrue(rolled.applyAllowed());
        assertTrue(rolled.diagnostics().isEmpty());
        assertTrue(fx.store.handle(fresh, ImportDryRunTest.STRINGS).load().isEmpty());
        assertEquals("source-bytes", new String(fx.files.readAllBytes(fx.root.resolve("legacy")), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(backupFile, fx.backups.manifest("rollback-ok"));
        assertTrue(fx.files.exists(fx.backups.directory("rollback-ok").resolve("files/legacy")));
        assertEquals("RTS-DATA-006", assertThrows(DataStoreException.class, () -> fx.framework.rollback("rollback-ok")).code());
        ImportDecision withoutDiscoverApply = new ImportDecision("never", ImportMode.APPLY, dry.kinds(), dry.onConflict(),
                dry.targetScope(), "sha256:x", true);
        assertEquals("RTS-DATA-006", assertThrows(DataStoreException.class, () -> fx.framework.apply(withoutDiscoverApply)).code());
    }
}
