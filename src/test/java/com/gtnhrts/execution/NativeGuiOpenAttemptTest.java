package com.gtnhrts.execution;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.gtnhrts.execution.NativeGuiOpenAttempt.Event.*;

class NativeGuiOpenAttemptTest {
    private static final class Window {
        final int x;
        Window(int x) { this.x = x; }
    }
    private NativeGuiOpenAttempt<Window> target() {
        return new NativeGuiOpenAttempt<>((gui, c) -> "T1".equals(gui) && c.x == 377);
    }

    @Test void synchronousLocalPreviewDoesNotUseUpTheSeparateFmlServerOpen() {
        NativeGuiOpenAttempt<Window> a = target();
        Window local = new Window(377), server = new Window(377);
        a.beginUse();
        assertEquals(LOCAL_PREVIEW, a.observe("T1", local, true));
        assertFalse(a.accepted(local));
        a.endUse();
        // FML 在 GuiOpenEvent 返回后才设置大于零的窗口编号。
        assertEquals(SERVER_CANDIDATE, a.observe("T1", server, true));
        assertTrue(a.accepted(server));
        assertFalse(a.accepted(local));
        assertFalse(a.accepted(new Window(377)));
        assertEquals(FOREIGN, a.observe("T1", new Window(377), true));
    }

    @Test void differentWorkbenchOrGuiDoesNotInheritThePendingOpen() {
        for (boolean wrongGui : new boolean[]{false, true}) {
            NativeGuiOpenAttempt<Window> a = target();
            a.beginUse();
            a.observe("T1", new Window(377), true);
            a.endUse();
            Window other = new Window(wrongGui ? 377 : 378);
            assertEquals(FOREIGN, a.observe(wrongGui ? "player GUI" : "T1", other, true));
            assertFalse(a.accepted(other));
            assertEquals(FOREIGN, a.observe("T1", new Window(377), true));
        }
    }

    @Test void staleOrPreviouslyPredictedObjectCannotReceiveClicks() {
        NativeGuiOpenAttempt<Window> a = target();
        Window local = new Window(377);
        assertEquals(FOREIGN, a.observe("T1", local, true));
        a.beginUse();
        a.observe("T1", local, true);
        a.endUse();
        assertEquals(FOREIGN, a.observe("T1", local, true));
        assertFalse(a.accepted(local));
        a.beginUse();
        a.endUse();
        Window serverOnly = new Window(377);
        assertEquals(SERVER_CANDIDATE, a.observe("T1", serverOnly, false));
        a.beginUse();
        assertFalse(a.accepted(serverOnly));
    }
}
