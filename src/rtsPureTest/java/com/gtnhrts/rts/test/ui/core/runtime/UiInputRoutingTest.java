package com.gtnhrts.rts.test.ui.core.runtime;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class UiInputRoutingTest {
    static final SessionView SESSION = new SessionView("world", 0, true, new UUID(1,1), "p", false, 1L);
    static final class Sink implements DiagnosticSink { final List<DiagnosticEvent> events = new ArrayList<>(); public void emit(DiagnosticEvent e){events.add(e);} }
    static UiRuntime runtime(Sink sink, boolean home) {
        UiRuntime r = new UiRuntime(UiRuntimeConfig.standard(), SESSION, null, sink);
        if (home) r.registerPage(new PageDescriptor(new PageId("home"), "rts.ui.home", null, 0, true));
        return r;
    }
    static UiInputEvent key(int code) { return new UiInputEvent(UiInputKind.KEY_DOWN, code, '\0', 0, 0, 0, 0, 0, false, ""); }
    static Overlay overlay(String id, OverlayKind kind, boolean modal, boolean pass, double z) {
        return new Overlay(id, kind, new PageId("home"), modal, pass, new Rect(0,0,10,10), z, Map.of());
    }
    @Test void topInteractiveLayerOwnsInputAndPassThroughDoesNot() {
        Sink sink = new Sink(); UiRuntime r = runtime(sink, true); r.openPage(new PageId("home"));
        int[] c = new int[4];
        r.registerInputConsumer(InputOwner.PAGE, (o,e,x)->{c[0]++;return new UiInputReply(true,o,true,false,false,false,false);});
        r.registerInputConsumer(InputOwner.POPUP, (o,e,x)->{c[1]++;return new UiInputReply(true,o,true,false,false,false,false);});
        r.registerInputConsumer(InputOwner.MODAL, (o,e,x)->{c[2]++;return new UiInputReply(true,o,true,false,false,false,false);});
        r.publishOverlay(overlay("hud", OverlayKind.HUD, false, true, 99));
        assertEquals(InputOwner.PAGE, r.onInput(key(28)).owner()); assertEquals(1,c[0]);
        r.publishOverlay(overlay("pop", OverlayKind.POPUP, false, false, 5));
        assertEquals(InputOwner.POPUP, r.onInput(key(28)).owner()); assertEquals(1,c[1]); assertEquals(1,c[0]);
        r.publishOverlay(overlay("modal", OverlayKind.SCREEN_MODAL, true, false, 10));
        assertEquals(InputOwner.MODAL, r.onInput(key(28)).owner()); assertEquals(1,c[2]); assertEquals(1,c[1]);
        assertFalse(r.registerInputConsumer(InputOwner.AUTOMATION_GUARD, (o,e,x)->null));
    }
    @Test void missingConsumerBlocksWorldAndReportsDiagnosticButWorldFallsThrough() {
        Sink sink = new Sink(); UiRuntime r = runtime(sink, true);
        UiInputReply world = r.onInput(key(28));
        assertFalse(world.handled()); assertEquals(InputOwner.WORLD, world.owner()); assertFalse(world.blockWorld());
        r.openPage(new PageId("home"));
        UiInputReply page = r.onInput(key(28));
        assertFalse(page.handled()); assertEquals(InputOwner.PAGE, page.owner()); assertTrue(page.blockWorld()); assertTrue(page.stopPropagation());
        assertEquals("RTS-UI-003", sink.events.get(0).reasonCode());
    }
    @Test void pointerAndDragAreReleasedOnFocusLossModalAndEmergencyStop() {
        Sink sink = new Sink(); UiRuntime r = runtime(sink, true); r.openPage(new PageId("home"));
        r.registerInputConsumer(InputOwner.PAGE, (o,e,x)-> new UiInputReply(true,o,true,false,e.kind()==UiInputKind.MOUSE_DOWN,false,false));
        var down = new UiInputEvent(UiInputKind.MOUSE_DOWN,0,'\0',0,0,0,0,0,false,"");
        assertTrue(r.onInput(down).capturePointer()); assertTrue(r.inputRouter().pressed()); assertTrue(r.inputRouter().dragging());
        r.inputRouter().onModalOpened();
        assertFalse(r.inputRouter().pressed()); assertFalse(r.inputRouter().dragging()); assertFalse(r.inputRouter().pointerCaptured()); assertTrue(r.inputRouter().releasePointerPending());
        r.registerInputConsumer(InputOwner.MODAL, (o,e,x)-> new UiInputReply(true,o,false,false,false,false,false));
        r.publishOverlay(overlay("m", OverlayKind.SCREEN_MODAL, true, false, 4));
        assertTrue(r.onInput(new UiInputEvent(UiInputKind.MOUSE_MOVE,0,'\0',0,0,0,0,0,false,"")).releasePointer());
        assertFalse(r.inputRouter().releasePointerPending());
        r.inputRouter().onEmergencyStop(); assertTrue(r.inputRouter().releasePointerPending());
        r.inputRouter().onFocusLost(); r.inputRouter().onPageChanged(); r.inputRouter().onScreenClosed(); assertTrue(r.inputRouter().releasePointerPending());
    }
}
