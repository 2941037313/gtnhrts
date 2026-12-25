package com.gtnhrts.rts.test.ui.core.runtime;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
class UiOverlayStackTest {
    @Test void stackOrdersByZThenIdRejectsOwnershipConflictsAndFiltersPassThrough() {
        LayerStack s = new LayerStack(); PageId home = new PageId("home"), tasks = new PageId("tasks");
        Overlay a = new Overlay("b", OverlayKind.POPUP, home, false, false, new Rect(0,0,1,1), 2, Map.of());
        Overlay b = new Overlay("a", OverlayKind.HUD, home, false, true, new Rect(0,0,1,1), 9, Map.of());
        Overlay c = new Overlay("c", OverlayKind.SCREEN_MODAL, home, true, false, new Rect(0,0,1,1), 20, Map.of());
        assertTrue(s.publish(a)); assertTrue(s.publish(b)); assertTrue(s.publish(c));
        assertEquals(List.of("c","a","b"), s.overlays().stream().map(Overlay::id).toList());
        assertEquals(InputOwner.MODAL, s.topInputOwner().orElseThrow());
        Overlay conflict = new Overlay("b", OverlayKind.POPUP, tasks, false, false, new Rect(0,0,1,1), 3, Map.of());
        assertFalse(s.publish(conflict)); assertEquals(3, s.overlays().size()); assertTrue(s.overlays().contains(a));
        Overlay updated = new Overlay("b", OverlayKind.POPUP, home, false, false, new Rect(0,0,1,1), 10, Map.of());
        assertTrue(s.publish(updated)); assertEquals("c", s.overlays().get(0).id()); assertEquals("b", s.overlays().get(1).id()); assertEquals(10.0, s.overlays().get(1).zOrder());
        assertTrue(s.remove("b")); assertEquals(2,s.clearOwner(home)); assertTrue(s.overlays().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new Overlay("x", OverlayKind.POPUP, home, true, true, new Rect(0,0,1,1), 0, Map.of()));
        SinkStub sink = new SinkStub(); UiRuntime r = new UiRuntime(UiRuntimeConfig.standard(), UiInputRoutingTest.SESSION, null, sink);
        r.registerPage(new PageDescriptor(home,"rts.ui.home",null,0,true)); String rev = r.revision(); assertTrue(r.publishOverlay(c)); assertEquals("2", r.revision());
        rev = r.revision(); Overlay conflictC = new Overlay("c", OverlayKind.SCREEN_MODAL, tasks, true, false, new Rect(0,0,1,1), 21, Map.of());
        assertFalse(r.publishOverlay(conflictC)); assertEquals(rev,r.revision());
        assertTrue(r.publishOverlay(new Overlay("z", OverlayKind.HUD, home, false, true, new Rect(0,0,1,1), 9, Map.of())));
        assertEquals(2, r.clearOverlays(home)); assertTrue(r.layers().overlays().isEmpty());
    }
    static final class SinkStub implements com.gtnhrts.rts.api.diag.DiagnosticSink { public void emit(com.gtnhrts.rts.api.diag.DiagnosticEvent e) {} }
}
