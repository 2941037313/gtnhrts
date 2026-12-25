package com.gtnhrts.rts.test.ui.core.runtime;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
class UiImeCompositionTest {
    @Test void composingEnterConsumesCommitBeforeTextFocusAndNextEnterReachesIt() {
        var sink = new UiInputRoutingTest.Sink(); UiRuntime r = UiInputRoutingTest.runtime(sink, true);
        r.focus().setTargets("page:home", java.util.List.of(new FocusTarget("input", new PageId("home"), true, true, new Rect(0,0,1,1))));
        r.openPage(new PageId("home"));
        int[] counts = new int[3];
        r.registerInputConsumer(InputOwner.IME_COMPOSING, (o,e,x)->{counts[0]++;return new UiInputReply(true,o,true,true,false,false,false);});
        r.registerInputConsumer(InputOwner.TEXT_FIELD, (o,e,x)->{counts[1]++;return new UiInputReply(true,o,true,false,false,false,false);});
        r.registerInputConsumer(InputOwner.PAGE, (o,e,x)->{counts[2]++;return new UiInputReply(true,o,true,false,false,false,false);});
        UiInputEvent text = new UiInputEvent(UiInputKind.TEXT, 0, 'n', 0, 0, 0, 0, 0, true, "ni");
        var r1 = r.onInput(text); assertTrue(r.ime().isComposing()); assertEquals(InputOwner.IME_COMPOSING, r1.owner()); assertEquals(1, counts[0]);
        var r2 = r.onInput(UiInputRoutingTest.key(ImeState.KEY_ENTER)); assertEquals(InputOwner.IME_COMPOSING, r2.owner()); assertTrue(r2.blockWorld()); assertFalse(r.ime().isComposing()); assertEquals(2, counts[0]); assertEquals(0, counts[1]); assertEquals(0, counts[2]);
        var r3 = r.onInput(UiInputRoutingTest.key(ImeState.KEY_ENTER)); assertEquals(InputOwner.TEXT_FIELD, r3.owner()); assertEquals(1, counts[1]); assertEquals(0, counts[2]);
    }
    @Test void escapeClearsCompositionFirstAndFocusLossClearsPreeditAndPointer() {
        var sink = new UiInputRoutingTest.Sink(); UiRuntime r = UiInputRoutingTest.runtime(sink, true); r.openPage(new PageId("home"));
        r.registerInputConsumer(InputOwner.IME_COMPOSING, (o,e,x)-> new UiInputReply(true,o,true,true,false,false,false));
        r.onInput(new UiInputEvent(UiInputKind.TEXT,0,'a',0,0,0,0,0,true,"a"));
        assertTrue(r.ime().isComposing());
        var esc = r.onInput(UiInputRoutingTest.key(ImeState.KEY_ESCAPE)); assertEquals(InputOwner.IME_COMPOSING, esc.owner()); assertTrue(esc.handled()); assertFalse(r.ime().isComposing()); assertEquals("", r.ime().preedit()); assertEquals(new PageId("home"), r.navigation().state().current());
        r.onInput(new UiInputEvent(UiInputKind.TEXT,0,'b',0,0,0,0,0,true,"b"));
        var lost = r.onInput(new UiInputEvent(UiInputKind.FOCUS_LOST,0,'\0',0,0,0,0,0,false,""));
        assertFalse(r.ime().isComposing()); assertEquals("", r.ime().preedit()); assertTrue(lost.releasePointer()); assertFalse(r.inputRouter().releasePointerPending());
    }
}
