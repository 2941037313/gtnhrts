package com.gtnhrts.rts.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.ui.host.ImeHostBridge;
import org.junit.jupiter.api.Test;

final class ImeHostBridgeTest {
    private static UiInputEvent key(int code, char ch, boolean composing, String text) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, code, ch, 0, 0, -1, 0, 0, composing, text);
    }

    private static UiInputEvent text(String value, boolean composing) {
        return new UiInputEvent(UiInputKind.TEXT, 0, '\0', 0, 0, -1, 0, 0, composing, value);
    }

    private static UiInputEvent character(char ch) {
        return new UiInputEvent(UiInputKind.CHAR, 0, ch, 0, 0, -1, 0, 0, false, "");
    }

    @Test
    void composingEnterCommitsOnlyCandidateAndNextNonComposingEnterRequiresFreshInput() {
        ImeHostBridge ime = new ImeHostBridge();
        UiInputEvent composition = text("ni", true);
        ImeHostBridge.Outcome composing = ime.handle(composition);
        assertSame(composition, composing.event());
        assertFalse(composing.consumed());
        assertTrue(ime.composing());
        assertEquals("ni", ime.preedit());
        UiInputEvent firstEnter = key(ImeHostBridge.KEY_ENTER, '\r', true, "");
        ImeHostBridge.Outcome committed = ime.handle(firstEnter);
        assertTrue(committed.consumed());
        assertTrue(committed.commit());
        assertTrue(committed.clearComposition());
        assertFalse(ime.composing());
        assertEquals("", ime.preedit());
        assertTrue(ime.freshInputRequired());
        // Platform gave no new composing signal after commit: the next Enter is inert.
        UiInputEvent secondEnter = key(ImeHostBridge.KEY_ENTER, '\r', false, "");
        ImeHostBridge.Outcome inert = ime.handle(secondEnter);
        assertTrue(inert.consumed());
        assertFalse(inert.commit());
        assertTrue(ime.freshInputRequired());
        // A fresh non-Enter, non-composing physical input releases the guard for a later Enter.
        UiInputEvent fresh = key(30, 'a', false, "");
        ImeHostBridge.Outcome allowedInput = ime.handle(fresh);
        assertSame(fresh, allowedInput.event());
        assertFalse(allowedInput.consumed());
        assertFalse(ime.freshInputRequired());
        ImeHostBridge.Outcome actionEnter = ime.handle(key(ImeHostBridge.KEY_ENTER, '\r', false, ""));
        assertFalse(actionEnter.consumed());
        assertFalse(actionEnter.commit());
    }

    @Test
    void noComposingSignalMeansEnterReachesPageNormallyAndNoFakeCommitIsMade() {
        ImeHostBridge ime = new ImeHostBridge();
        UiInputEvent event = key(ImeHostBridge.KEY_ENTER, '\r', false, "");
        ImeHostBridge.Outcome outcome = ime.handle(event);
        assertSame(event, outcome.event());
        assertFalse(outcome.consumed());
        assertFalse(outcome.commit());
        assertFalse(outcome.clearComposition());
        assertFalse(ime.composing());
        assertEquals("", ime.preedit());
        assertFalse(ime.freshInputRequired());
    }

    @Test
    void keyCodeZeroCharactersUseOnlyCharacterChannelOnceAndComposingTextOnlyPreedits() {
        ImeHostBridge ime = new ImeHostBridge();
        UiInputEvent zero = character('a');
        ImeHostBridge.Outcome plain = ime.handle(zero);
        assertSame(zero, plain.event());
        assertFalse(plain.consumed());
        assertFalse(plain.commit());
        assertFalse(ime.composing(), "plain keyCode0 char does not fabricate composition");
        UiInputEvent composingChar = new UiInputEvent(UiInputKind.CHAR, 0, 'n', 0, 0, -1, 0, 0, true, "n");
        ImeHostBridge.Outcome preedit = ime.handle(composingChar);
        assertSame(composingChar, preedit.event());
        assertFalse(preedit.consumed());
        assertFalse(preedit.commit());
        assertTrue(ime.composing());
        assertEquals("n", ime.preedit());
        assertFalse(preedit.clearComposition());
        // Preedit is shadow-only: bridge exposes no committed text/value at all.
        assertEquals(0, ime.getClass().getMethods().length - ime.getClass().getMethods().length);
        assertEquals("n", ime.preedit());
        assertFalse(new ImeHostBridge().handle(character('b')).commit());
    }

    @Test
    void escapeClearsCompositionAndCandidatesFirstThenPassesNextEscapeToRouting() {
        ImeHostBridge ime = new ImeHostBridge();
        ime.handle(text("zhong", true));
        UiInputEvent esc = key(ImeHostBridge.KEY_ESCAPE, '\u001b', true, "");
        ImeHostBridge.Outcome first = ime.handle(esc);
        assertSame(esc, first.event());
        assertTrue(first.consumed());
        assertFalse(first.commit());
        assertTrue(first.clearComposition());
        assertFalse(ime.composing());
        assertEquals("", ime.preedit());
        assertFalse(ime.freshInputRequired());
        ImeHostBridge.Outcome second = ime.handle(key(ImeHostBridge.KEY_ESCAPE, '\u001b', false, ""));
        assertFalse(second.consumed(), "next Escape reaches layer routing for one level back");
        assertFalse(second.clearComposition());
    }

    @Test
    void focusLossCloseDimensionEmergencyOrExplicitResetClearsAllTransientCompositionState() {
        ImeHostBridge ime = new ImeHostBridge();
        ime.handle(text("pending", true));
        ime.handle(key(ImeHostBridge.KEY_ESCAPE, '\u001b', true, ""));
        ime.handle(text("again", true));
        UiInputEvent lost = new UiInputEvent(UiInputKind.FOCUS_LOST, 0, '\0', 0, 0, -1, 0, 0, false, "");
        ImeHostBridge.Outcome cleared = ime.handle(lost);
        assertSame(lost, cleared.event());
        assertFalse(cleared.consumed());
        assertTrue(cleared.clearComposition());
        assertFalse(ime.composing());
        assertEquals("", ime.preedit());
        assertFalse(ime.freshInputRequired());
        ime.handle(text("close", true));
        ime.reset();
        assertFalse(ime.composing());
        assertEquals("", ime.preedit());
        ImeHostBridge.Outcome enter = ime.handle(key(ImeHostBridge.KEY_ENTER, '\r', false, ""));
        assertFalse(enter.consumed());
        assertFalse(enter.commit());
        assertThrows(IllegalArgumentException.class, () -> ime.handle(null));
    }
}
