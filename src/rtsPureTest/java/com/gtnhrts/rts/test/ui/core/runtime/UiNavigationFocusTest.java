package com.gtnhrts.rts.test.ui.core.runtime;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import java.util.List;
import org.junit.jupiter.api.Test;
class UiNavigationFocusTest {
    @Test void invalidRoutesFallBackRepeatedAndFullStacksBehaveAndRootBackReturnsFalse() {
        var sink = new UiInputRoutingTest.Sink(); UiRuntime r = new UiRuntime(new UiRuntimeConfig(2,200), UiInputRoutingTest.SESSION, null, sink);
        assertFalse(r.registerPage(new PageDescriptor(new PageId("BAD"),"k",null,0,true)));
        r.registerPage(new PageDescriptor(new PageId("home"),"rts.home",null,0,true));
        r.registerPage(new PageDescriptor(new PageId("tasks"),"rts.tasks",null,1,false));
        r.registerPage(new PageDescriptor(new PageId("rts.mod.page"),"rts.mod",null,2,false));
        r.registerPage(new PageDescriptor(new PageId("settings"),"rts.settings",null,3,false));
        assertTrue(r.openPage(new PageId("tasks"))); assertFalse(r.openPage(new PageId("tasks")));
        assertTrue(r.openPage(new PageId("home"))); assertTrue(r.openPage(new PageId("rts.mod.page"))); assertTrue(r.openPage(new PageId("settings")));
        assertEquals(List.of(new PageId("home"), new PageId("rts.mod.page")), r.navigation().state().backStack(), "oldest tasks dropped at max 2");
        assertTrue(r.back()); assertEquals(new PageId("rts.mod.page"), r.navigation().state().current()); assertTrue(r.back()); assertEquals(new PageId("home"), r.navigation().state().current());
        String rev = r.revision(); assertFalse(r.openPage(new PageId("unknown"))); assertEquals(rev,r.revision());
        assertEquals("RTS-UI-002", sink.events.get(0).reasonCode());
        assertTrue(r.openPage(new PageId("tasks")));
        assertTrue(r.openPage(new PageId("bogus"))); assertEquals(new PageId("home"), r.navigation().state().current()); assertEquals("rts.ui.runtime.pageNotFound", sink.events.get(sink.events.size()-1).fields().get("messageKey"));
        assertTrue(r.back()); assertEquals(new PageId("tasks"), r.navigation().state().current());
        r.navigation().close(); assertFalse(r.navigation().state().hasPage()); assertFalse(r.back());
    }
    @Test void focusSkipsDisabledCyclesRestoresOnOverlayCloseAndScrollClamps() {
        var r = UiInputRoutingTest.runtime(new UiInputRoutingTest.Sink(), true); PageId home = new PageId("home");
        r.focus().setTargets("page:home", List.of(new FocusTarget("off",home,false,false,new Rect(0,0,1,1)), new FocusTarget("a",home,true,false,new Rect(0,0,1,1)), new FocusTarget("b",home,true,true,new Rect(0,0,1,1))));
        r.openPage(home); assertEquals("a", r.focus().focused().orElseThrow().id()); assertTrue(r.focus().focusNext()); assertEquals("b", r.focus().focused().orElseThrow().id()); assertTrue(r.focus().isTextInputFocused());
        assertTrue(r.focus().focusNext()); assertEquals("a", r.focus().focused().orElseThrow().id()); assertTrue(r.focus().focusPrevious()); assertEquals("b", r.focus().focused().orElseThrow().id());
        r.focus().focus("page:home","a"); assertTrue(r.focus().isTextInputFocused()==false);
        Overlay popup = new Overlay("p", OverlayKind.POPUP, home, false, false, new Rect(0,0,1,1), 1, java.util.Map.of());
        assertTrue(r.publishOverlay(popup)); assertTrue(r.focus().focused().isEmpty()); assertTrue(r.removeOverlay("p")); assertEquals("a", r.focus().focused().orElseThrow().id());
        ScrollState s = r.measure(home,"list",100,500); assertEquals(400,s.maxOffset()); assertEquals(300,r.scrollBy(home,"list",300).offset());
        assertEquals(400,r.scrollTo(home,"list",9999).offset()); assertEquals(0,r.scrollTo(home,"list",-50).offset());
        r.scrollTo(home,"list",300); ScrollState shrunk = r.measure(home,"list",100,120); assertEquals(20,shrunk.maxOffset()); assertEquals(20,shrunk.offset());
        assertEquals(0,r.measure(home,"list",200,120).offset()); assertThrows(IllegalArgumentException.class, () -> new ScrollState(home,"bad",-1,0,10,10));
    }
}
