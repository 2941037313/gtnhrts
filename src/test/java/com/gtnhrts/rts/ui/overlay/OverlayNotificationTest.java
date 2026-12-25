package com.gtnhrts.rts.ui.overlay;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.kit.canvas.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class OverlayNotificationTest {
    private static Overlay note(String id, String severity, String key, long created, long ttl, boolean persistent) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("severity", severity); d.put("messageKey", key); d.put("createdTick", created);
        d.put("ttlTicks", ttl); d.put("persistent", persistent);
        return new Overlay(id, OverlayKind.NOTIFICATION, OverlayHostTest.PAGE, false, false,
                new Rect(300, 20, 180, 32), OverlayZOrder.NOTIFICATION, d);
    }
    @Test
    void sameIdUpdatesInPlaceWithoutDuplicateAndTtlExpiresByTickOnly() {
        NotificationQueue q = new NotificationQueue(8, null);
        assertTrue(q.publish(note("n1", "INFO", "rts.ui.overlay.hud.queue", 10, 5, false)));
        assertTrue(q.publish(note("n2", "WARN", "rts.ui.overlay.map.toggle", 10, 5, false)));
        Overlay duplicate = note("n1", "INFO", "rts.ui.overlay.hud.queue", 10, 5, false);
        assertFalse(q.publish(duplicate));
        Overlay updated = note("n1", "WARN", "rts.ui.overlay.hud.paused", 11, 5, false);
        assertTrue(q.publish(updated));
        assertEquals(2, q.size());
        assertEquals(List.of("n1", "n2"), q.items().stream().map(Overlay::id).toList());
        assertEquals("rts.ui.overlay.hud.paused", q.items().get(0).data().get("messageKey"));
        assertTrue(q.expire(14).isEmpty());
        // n1 created 11 expires at 16; n2 created 10 expires at 15.
        assertEquals(List.of("n2"), q.expire(15).stream().map(Overlay::id).toList());
        assertEquals(1, q.size());
        assertEquals("n1", q.expire(16).get(0).id());
        assertTrue(q.items().isEmpty());
    }
    @Test
    void errorPersistsUntilDismissedAndMuteIsLocalOnly() {
        NotificationQueue q = new NotificationQueue(8, null);
        assertTrue(q.publish(note("err", "ERROR", "rts.ui.overlay.overlay.stale", 0, 1, false)));
        assertTrue(q.publish(note("pending", "WARN", "rts.ui.overlay.state.outcomeUnknown", 0, 1, true)));
        assertTrue(q.expire(1_000_000).isEmpty());
        assertEquals(2, q.size());
        q.setMuted(true);
        assertTrue(q.muted());
        assertEquals(2, q.size(), "muting does not delete or mutate notifications");
        assertEquals("err", q.dismiss("err").orElseThrow().id());
        assertTrue(q.find("err").isEmpty());
        assertTrue(q.expire(1_000_000).isEmpty());
        assertEquals("pending", q.dismiss("pending").orElseThrow().id());
        assertTrue(q.items().isEmpty());
        assertTrue(q.publish(note("missing-id", "INFO", "rts.ui.overlay.hud.title", 0, 1, false)));
        assertTrue(q.dismiss("unknown").isEmpty());
    }
    @Test
    void boundedQueueDropsOldestNonErrorAndEmitsOneExistingCodeDiagnostic() {
        List<DiagnosticEvent> events = new ArrayList<>();
        NotificationQueue q = new NotificationQueue(3, events::add);
        q.publish(note("err", "ERROR", "rts.ui.overlay.overlay.stale", 0, 0, false));
        q.publish(note("info", "INFO", "rts.ui.overlay.hud.title", 0, 0, false));
        q.publish(note("warn", "WARN", "rts.ui.overlay.hud.paused", 0, 0, false));
        q.publish(note("new", "INFO", "rts.ui.overlay.hud.queue", 0, 0, false));
        assertEquals(3, q.size());
        assertEquals(1, q.droppedCount());
        assertTrue(q.find("err").isPresent());
        assertTrue(q.find("info").isEmpty(), "oldest non-error must be evicted first");
        assertTrue(q.find("warn").isPresent()); assertTrue(q.find("new").isPresent());
        DiagnosticEvent overflow = events.get(events.size() - 1);
        assertEquals("RTS-UI-003", overflow.reasonCode());
        assertEquals("overflow", overflow.fields().get("reason"));
        assertEquals("info", overflow.fields().get("dropped"));
        NotificationQueue defaults = new NotificationQueue();
        assertEquals(32, defaults.capacity());
        for (int i = 0; i < 40; i++) defaults.publish(note("bulk-" + i, "INFO", "rts.ui.overlay.hud.title", i, 100, false));
        assertEquals(NotificationQueue.DEFAULT_CAPACITY, defaults.size());
        assertEquals(8, defaults.droppedCount());
        assertTrue(defaults.find("bulk-0").isEmpty());
        assertTrue(defaults.find("bulk-39").isPresent());
    }
    @Test
    void paintersAreThemeDrivenBoundedAndRespectMuteAndSeverityVisuals() {
        OverlayHostTest.Fixture f = new OverlayHostTest.Fixture();
        Overlay info = note("info", "INFO", "rts.ui.overlay.hud.title", 0, 10, false);
        Overlay error = note("error", "ERROR", "rts.ui.overlay.overlay.stale", 0, 10, false);
        Canvas2D a = new Canvas2D(640, 360);
        NotificationOverlay.paint(a, info, f.theme, f.text, false);
        Canvas2D b = new Canvas2D(640, 360);
        NotificationOverlay.paint(b, error, f.theme, f.text, false);
        assertTrue(a.invalidOps().isEmpty() && b.invalidOps().isEmpty());
        assertFalse(a.ops().isEmpty() && b.ops().isEmpty());
        int accent = f.theme.argb("accent"), danger = f.theme.argb("danger");
        assertNotEquals(accent, danger);
        assertTrue(a.ops().stream().anyMatch(op -> op.color() == accent));
        assertTrue(b.ops().stream().anyMatch(op -> op.color() == danger));
        Canvas2D muted = new Canvas2D(640, 360);
        NotificationOverlay.paint(muted, info, f.theme, f.text, true);
        assertTrue(muted.invalidOps().isEmpty());
        Canvas2D island = new Canvas2D(640, 360);
        Overlay expanded = new Overlay("island", OverlayKind.ISLAND, OverlayHostTest.PAGE, false, false,
                new Rect(200, 4, 200, 120), 650.0d, Map.of("titleKey", "rts.ui.overlay.island.session"));
        IslandOverlay.paint(island, expanded, f.theme, f.text, true);
        IslandOverlay.paint(island, expanded, f.theme, f.text, false);
        assertTrue(island.invalidOps().isEmpty());
        Canvas2D hud = new Canvas2D(640, 360);
        HudOverlay.paint(hud, new Overlay("hud", OverlayKind.HUD, OverlayHostTest.PAGE, false, true,
                new Rect(0, 0, 180, 22), OverlayZOrder.HUD, Map.of("automation", true, "queue", 4)), f.theme, f.text);
        assertTrue(hud.invalidOps().isEmpty());
        assertFalse(hud.ops().isEmpty());
    }
}
