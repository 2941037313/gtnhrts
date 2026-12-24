package com.gtnhrts.rts.test.core.migrate;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.migrate.*;
import java.util.List;
import org.junit.jupiter.api.Test;

final class ImportConflictTest {
    private static DataKey key(ImportDryRunTest.Fixture fx, String name) {
        return new DataKey(fx.target, DataKey.NO_DIMENSION, "routes", name);
    }
    @Test
    void defaultSkipPreservesExistingTargetAndReportsConflict() {
        var fx = new ImportDryRunTest.Fixture();
        fx.seed("legacy.json", "legacy");
        DataKey shared = key(fx, "shared");
        String existing = fx.store.handle(shared, ImportDryRunTest.STRINGS).save("existing", null);
        fx.registry.register(new ImportDryRunTest.Scripted(ImportKind.QUEUE, "q").docs("shared=newvalue", "fresh=added"));
        fx.framework.discover(fx.root);
        ImportDecision dry = fx.decision("conflict-skip", ImportMode.DRY_RUN, ImportKind.QUEUE);
        ImportReport report = fx.framework.dryRun("conflict-skip", dry);
        ImportReport applied = fx.framework.apply(new ImportDecision("conflict-skip", ImportMode.APPLY, dry.kinds(),
                ConflictPolicy.SKIP, dry.targetScope(), report.dryRunDigest(), true));
        assertTrue(applied.applyAllowed());
        assertEquals(1, applied.accepted().get(ImportKind.QUEUE));
        assertEquals(1, applied.skipped().get(ImportKind.QUEUE));
        assertEquals(1, applied.conflicts().get(ImportKind.QUEUE));
        assertEquals(1, applied.conflictList().size());
        assertEquals("shared", applied.conflictList().get(0).sourceKey());
        assertEquals(List.of("SKIP", "KEEP_BOTH"), applied.conflictList().get(0).options());
        assertEquals("existing", fx.store.handle(shared, ImportDryRunTest.STRINGS).load().orElseThrow());
        assertEquals("existing", fx.store.handle(shared, ImportDryRunTest.STRINGS).load().orElseThrow());
        assertEquals("added", fx.store.handle(key(fx, "fresh"), ImportDryRunTest.STRINGS).load().orElseThrow());
        assertTrue(fx.store.handle(key(fx, "shared-2"), ImportDryRunTest.STRINGS).load().isEmpty());
    }
    @Test
    void keepBothAppendsNumberedKeyWithoutOverwriteAndRollbackOnlyRemovesNewKey() {
        var fx = new ImportDryRunTest.Fixture();
        fx.seed("legacy.json", "legacy");
        DataKey shared = key(fx, "shared");
        fx.store.handle(shared, ImportDryRunTest.STRINGS).save("existing", null);
        fx.registry.register(new ImportDryRunTest.Scripted(ImportKind.QUEUE, "q").docs("shared=newvalue"));
        fx.framework.discover(fx.root);
        ImportDecision dry = new ImportDecision("conflict-both", ImportMode.DRY_RUN,
                fx.decision("conflict-both", ImportMode.DRY_RUN, ImportKind.QUEUE).kinds(),
                ConflictPolicy.KEEP_BOTH, fx.decision("conflict-both", ImportMode.DRY_RUN, ImportKind.QUEUE).targetScope(),
                null, false);
        fx.framework.dryRun("conflict-both", dry);
        ImportReport applied = fx.framework.apply(new ImportDecision("conflict-both", ImportMode.APPLY, dry.kinds(),
                ConflictPolicy.KEEP_BOTH, dry.targetScope(), fx.framework.lastDryRun("conflict-both").orElseThrow().dryRunDigest(), true));
        assertTrue(applied.applyAllowed());
        assertEquals(1, applied.accepted().get(ImportKind.QUEUE));
        assertEquals(1, applied.conflicts().get(ImportKind.QUEUE));
        assertEquals("existing", fx.store.handle(shared, ImportDryRunTest.STRINGS).load().orElseThrow());
        DataKey kept = key(fx, "shared-2");
        assertEquals("newvalue", fx.store.handle(kept, ImportDryRunTest.STRINGS).load().orElseThrow());
        assertTrue(fx.framework.rollback("conflict-both").applyAllowed());
        assertEquals("existing", fx.store.handle(shared, ImportDryRunTest.STRINGS).load().orElseThrow());
        assertTrue(fx.store.handle(kept, ImportDryRunTest.STRINGS).load().isEmpty());
    }
}
