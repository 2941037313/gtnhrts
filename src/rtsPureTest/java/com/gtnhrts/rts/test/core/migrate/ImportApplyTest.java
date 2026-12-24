package com.gtnhrts.rts.test.core.migrate;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.migrate.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

final class ImportApplyTest {
    @Test
    void applyRequiresConfirmDigestStableSourcesAndWritesOnlyToExplicitScope() throws Exception {
        var fx = new ImportDryRunTest.Fixture();
        String original = "{\"rows\":[\"one\",\"two\"]}";
        fx.seed("config/queues/a.json", original);
        fx.registry.register(new ImportDryRunTest.Scripted(ImportKind.QUEUE, "q").docs("alpha=one", "beta=two"));
        fx.framework.discover(fx.root);
        ImportDecision dry = fx.decision("apply-1", ImportMode.DRY_RUN, ImportKind.QUEUE);
        ImportReport report = fx.framework.dryRun("apply-1", dry);
        ImportDecision apply = new ImportDecision("apply-1", ImportMode.APPLY, dry.kinds(), dry.onConflict(),
                dry.targetScope(), report.dryRunDigest(), true);
        ImportDecision noConfirm = new ImportDecision("apply-1", ImportMode.APPLY, dry.kinds(), dry.onConflict(),
                dry.targetScope(), report.dryRunDigest(), false);
        assertEquals("RTS-DATA-006", assertThrows(DataStoreException.class, () -> fx.framework.apply(noConfirm)).code());
        ImportDecision wrongDigest = new ImportDecision("apply-1", ImportMode.APPLY, dry.kinds(), dry.onConflict(),
                dry.targetScope(), "sha256:bad", true);
        assertEquals("RTS-DATA-006", assertThrows(DataStoreException.class, () -> fx.framework.apply(wrongDigest)).code());
        ImportDecision missingScope = new ImportDecision("scope-missing", ImportMode.DRY_RUN, dry.kinds(),
                ConflictPolicy.SKIP, null, null, false);
        assertEquals("RTS-DATA-010", assertThrows(DataStoreException.class,
                () -> fx.framework.dryRun("scope-missing", missingScope)).code());
        assertTrue(fx.store.handle(new DataKey(fx.target, DataKey.NO_DIMENSION, "routes", "alpha"), ImportDryRunTest.STRINGS).load().isEmpty());

        ImportReport applied = fx.framework.apply(apply);
        assertTrue(applied.applyAllowed());
        assertEquals(report.dryRunDigest(), applied.dryRunDigest());
        assertEquals(2, applied.accepted().get(ImportKind.QUEUE));
        assertEquals(0, applied.rejectedTotal());
        DataKey alpha = new DataKey(fx.target, DataKey.NO_DIMENSION, "routes", "alpha");
        DataKey beta = new DataKey(fx.target, DataKey.NO_DIMENSION, "routes", "beta");
        assertEquals("one", fx.store.handle(alpha, ImportDryRunTest.STRINGS).load().orElseThrow());
        assertEquals("two", fx.store.handle(beta, ImportDryRunTest.STRINGS).load().orElseThrow());
        assertEquals(original, new String(fx.files.readAllBytes(fx.root.resolve("config/queues/a.json")), StandardCharsets.UTF_8));
        String manifest = fx.backups.manifest("apply-1");
        assertTrue(manifest.contains(report.sources().get(0).sha256()));
        assertTrue(fx.files.exists(fx.backups.directory("apply-1").resolve("files/config/queues/a.json")));
    }

    @Test
    void sourceChangeAfterDryRunIsRejectedWithData009() throws Exception {
        var fx = new ImportDryRunTest.Fixture();
        fx.seed("data.json", "before");
        fx.registry.register(new ImportDryRunTest.Scripted(ImportKind.QUEUE, "q").docs("alpha=one"));
        fx.framework.discover(fx.root);
        ImportDecision dry = fx.decision("stale", ImportMode.DRY_RUN, ImportKind.QUEUE);
        ImportReport report = fx.framework.dryRun("stale", dry);
        fx.files.delete(fx.root.resolve("data.json"));
        fx.files.seed(fx.root.resolve("data.json"), "after".getBytes(StandardCharsets.UTF_8));
        ImportDecision apply = new ImportDecision("stale", ImportMode.APPLY, dry.kinds(), dry.onConflict(),
                dry.targetScope(), report.dryRunDigest(), true);
        assertEquals("RTS-DATA-009", assertThrows(DataStoreException.class, () -> fx.framework.apply(apply)).code());
        assertTrue(fx.store.handle(new DataKey(fx.target, DataKey.NO_DIMENSION, "routes", "alpha"), ImportDryRunTest.STRINGS).load().isEmpty());
        assertEquals("after", new String(fx.files.readAllBytes(fx.root.resolve("data.json")), StandardCharsets.UTF_8));
    }
}
