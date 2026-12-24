package com.gtnhrts.rts.test.core.module.health;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.module.health.*;
import com.gtnhrts.rts.test.core.module.health.testkit.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ModuleRetentionTest {
    private static ModuleDataRef ref(String kind, String name, boolean exists, boolean backup, boolean quarantined, String state) {
        DataKey key = new DataKey(ScopeId.solo("World"), kind.equals("tasks") ? DataKey.NO_DIMENSION : 0, kind, name);
        return new ModuleDataRef(key, "solo/s_world-a9ad702b/" + kind + "/" + name + ".rtsd", exists, backup, quarantined, state);
    }
    @Test
    void readOnlyInventoryReportsRetentionRecoveryUnreadableAndTooNew() {
        ModuleId alpha = new ModuleId("alpha");
        ModuleId beta = new ModuleId("beta");
        ModuleId gamma = new ModuleId("gamma");
        ModuleId delta = new ModuleId("delta");
        ModuleId empty = new ModuleId("empty");
        FakeDataInventory inventory = new FakeDataInventory()
                .put(alpha, ref("queue", "main", true, true, false, "CURRENT"))
                .put(beta, ref("storage-cache", "cache", true, false, true, "UNREADABLE"))
                .put(gamma, ref("tasks", "main", true, false, false, "TOO_NEW"));
        FakeSink sink = new FakeSink();
        ModuleHealthDiagnostics diagnostics = new ModuleHealthDiagnostics(sink,
                Clock.fixed(Instant.parse("2026-12-23T15:20:00Z"), ZoneOffset.UTC), HealthPolicy.standard());
        ModuleRetentionService service = new ModuleRetentionService(inventory, diagnostics);
        ModuleRetentionStatus a = service.refresh(alpha, 5);
        assertTrue(a.retained());
        assertTrue(a.dataPresent());
        assertTrue(a.recoveryAvailable());
        assertFalse(a.unreadable());
        assertFalse(a.tooNew());
        assertNull(a.reasonCode());
        assertEquals(1, a.refs().size());
        assertEquals(5, a.checkedAtTick());
        assertEquals("CURRENT", a.refs().get(0).versionState());
        assertThrows(UnsupportedOperationException.class, () -> a.refs().add(a.refs().get(0)));
        ModuleRetentionStatus b = service.refresh(beta, 5);
        assertTrue(b.unreadable());
        assertFalse(b.tooNew());
        assertEquals("RTS-MOD-008", b.reasonCode());
        assertTrue(b.recoveryAvailable());
        assertTrue(b.retained());
        ModuleRetentionStatus g = service.refresh(gamma, 5);
        assertTrue(g.tooNew());
        assertFalse(g.unreadable());
        assertEquals("RTS-MOD-008", g.reasonCode());
        assertEquals(2, sink.count("RTS-MOD-008"));
        // Repeated refresh within cooldown is read-only and does not flood diagnostics.
        ModuleRetentionStatus gAgain = service.refresh(gamma, 6);
        assertTrue(gAgain.retained());
        assertEquals(2, sink.count("RTS-MOD-008"));
        inventory.failScan = true;
        ModuleRetentionStatus d = service.refresh(delta, 7);
        assertTrue(d.unreadable());
        assertTrue(d.dataPresent());
        assertTrue(d.retained());
        assertEquals("RTS-MOD-008", d.reasonCode());
        inventory.failScan = false;
        ModuleRetentionStatus e = service.refresh(empty, 8);
        assertFalse(e.dataPresent());
        assertFalse(e.hasData());
        assertTrue(e.retained());
        assertTrue(e.refs().isEmpty());
        assertEquals(3, sink.count("RTS-MOD-008"));
        assertEquals("rts.core.module.dataUnreadable", sink.events().get(0).fields().get("messageKey"));
    }
    @Test
    void dataReferenceRejectsAbsoluteTraversalAndBackslashPaths() {
        DataKey key = new DataKey(ScopeId.global(), DataKey.NO_DIMENSION, "ui-state", "home");
        for (String bad : List.of("", "/etc/passwd", "\\windows\\x", "C:/Users/x", "../secret", "a/../b", "a\\b")) {
            assertThrows(IllegalArgumentException.class, () -> new ModuleDataRef(key, bad, true, false, false, "CURRENT"), bad);
        }
        assertThrows(NullPointerException.class, () -> new ModuleDataRef(key, "valid/path", true, false, false, null));
        assertThrows(IllegalArgumentException.class, () -> new ModuleRetentionStatus(new ModuleId("alpha"), true, true, false, false, true, List.of(), null, 0));
        assertThrows(IllegalArgumentException.class, () -> new ModuleRetentionStatus(new ModuleId("alpha"), true, false, false, false, false, List.of(), null, 0));
        assertThrows(IllegalArgumentException.class, () -> new PendingWork(-1, 0, 0, 0, 0, 0, 0));
    }

    @Test
    void nullInventoryScanAndNullRefsAreUnreadableAndRetainedNotTreatedAsEmpty() {
        ModuleId alpha = new ModuleId("alpha");
        ModuleId beta = new ModuleId("beta");
        FakeDataInventory inventory = new FakeDataInventory();
        inventory.returnNull = true;
        FakeSink sink = new FakeSink();
        ModuleRetentionService service = new ModuleRetentionService(inventory, new ModuleHealthDiagnostics(sink,
                Clock.fixed(Instant.parse("2026-12-23T15:20:00Z"), ZoneOffset.UTC), HealthPolicy.standard()));
        ModuleRetentionStatus unknown = service.refresh(alpha, 9);
        assertTrue(unknown.unreadable());
        assertTrue(unknown.dataPresent());
        assertTrue(unknown.retained());
        assertFalse(unknown.tooNew());
        assertFalse(unknown.recoveryAvailable());
        assertEquals("RTS-MOD-008", unknown.reasonCode());
        assertTrue(unknown.refs().isEmpty());
        assertEquals(1, sink.count("RTS-MOD-008"));
        assertEquals("true", sink.events().get(0).fields().get("unreadable"));

        inventory.returnNull = false;
        inventory.put(beta, (ModuleDataRef) null);
        ModuleRetentionStatus malformed = service.refresh(beta, 10);
        assertTrue(malformed.unreadable());
        assertTrue(malformed.dataPresent());
        assertTrue(malformed.retained());
        assertEquals("RTS-MOD-008", malformed.reasonCode());
        assertEquals(2, sink.count("RTS-MOD-008"));
        // The diagnostic helper tolerates null raw fields instead of failing the caller.
        ModuleHealthDiagnostics diagnostics = new ModuleHealthDiagnostics(sink,
                Clock.fixed(Instant.parse("2026-12-23T15:20:00Z"), ZoneOffset.UTC), HealthPolicy.standard());
        assertTrue(diagnostics.emit("alpha", "RTS-MOD-007", "rts.core.module.runtimeFailure", com.gtnhrts.rts.api.diag.Severity.INFO, 1, null));
    }
}
