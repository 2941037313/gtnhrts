package com.gtnhrts.rts.ui.compat.nei;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import org.junit.jupiter.api.Test;

final class NeiInputPolicyTest {
    private static UiInputEvent key(int code, char ch) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, code, ch, 0, 0, 0, 0, 0, false, "");
    }

    private static UiInputEvent text(String text) {
        return new UiInputEvent(UiInputKind.TEXT, 0, (char) 0, 0, 0, 0, 0, 0, false, text);
    }

    private static UiInputEvent mouse(UiInputKind kind, int x, int y) {
        return new UiInputEvent(kind, 0, (char) 0, x, y, 0, 0, 0, false, "");
    }

    @Test
    void absentOrClosedNeiLeavesEveryEventWithR2Page() {
        UiInputEvent b = key(66, 'b');
        assertEquals(InputOwner.PAGE, NeiInputPolicy.ownerOf(b, NeiInputPolicy.Focus.none()));
        assertTrue(NeiInputPolicy.r2MayHandle(b, null));
        // Available NEI that is not showing claims nothing.
        NeiInputPolicy.Focus closed = new NeiInputPolicy.Focus(true, false, true, true, true, false);
        assertEquals(InputOwner.PAGE, NeiInputPolicy.ownerOf(key(80, 'p'), closed));
        assertEquals(InputOwner.PAGE, NeiInputPolicy.ownerOf(key(75, 'k'), closed));
        assertEquals(InputOwner.PAGE, NeiInputPolicy.ownerOf(text("steel"), closed));
        assertEquals(InputOwner.PAGE, NeiInputPolicy.ownerOf(mouse(UiInputKind.MOUSE_DOWN, 5, 5), closed));
    }

    @Test
    void neiSearchFocusOwnsKeysAndComposingImeAlwaysWins() {
        NeiInputPolicy.Focus search = NeiInputPolicy.Focus.available(true, false, false, false);
        UiInputEvent b = key(66, 'b');
        UiInputEvent p = key(80, 'p');
        UiInputEvent k = key(75, 'k');
        UiInputEvent enter = key(10, '\n');
        UiInputEvent esc = key(27, (char) 27);
        for (UiInputEvent event : new UiInputEvent[] {b, p, k, enter, esc, text("iron")}) {
            assertEquals(InputOwner.NEI, NeiInputPolicy.ownerOf(event, search));
            assertFalse(NeiInputPolicy.r2MayHandle(event, search), "R2 shortcuts/text handling must not run");
        }
        // An IME composition (flag on the event or in the host focus) outranks NEI itself.
        UiInputEvent composing = new UiInputEvent(UiInputKind.KEY_DOWN, 10, '\n', 0, 0, 0, 0, 0, true, "");
        assertEquals(InputOwner.IME_COMPOSING, NeiInputPolicy.ownerOf(composing, search));
        assertFalse(NeiInputPolicy.r2MayHandle(composing, search));
        NeiInputPolicy.Focus ime = NeiInputPolicy.Focus.available(true, false, false, true);
        assertEquals(InputOwner.IME_COMPOSING, NeiInputPolicy.ownerOf(enter, ime));
        UiInputReply imeReply = NeiInputPolicy.neiConsumerReply(enter, ime);
        assertFalse(imeReply.handled());
        assertEquals(InputOwner.IME_COMPOSING, imeReply.owner());
        assertFalse(imeReply.capturePointer());
        assertFalse(imeReply.requestTextFocus());
    }

    @Test
    void neiClaimsOnlyPointerOverItsOwnSurfaceWhenNotTextFocused() {
        NeiInputPolicy.Focus overNei = NeiInputPolicy.Focus.available(false, false, true, false);
        assertEquals(InputOwner.NEI, NeiInputPolicy.ownerOf(mouse(UiInputKind.MOUSE_DOWN, 900, 100), overNei));
        assertEquals(InputOwner.NEI, NeiInputPolicy.ownerOf(mouse(UiInputKind.WHEEL, 900, 100), overNei));
        NeiInputPolicy.Focus outside = NeiInputPolicy.Focus.available(false, false, false, false);
        UiInputEvent clickOnR2 = mouse(UiInputKind.MOUSE_DOWN, 20, 20);
        assertEquals(InputOwner.PAGE, NeiInputPolicy.ownerOf(clickOnR2, outside),
                "R2 must not steal pointer ownership from NEI, and NEI must not claim pointer outside itself");
        assertTrue(NeiInputPolicy.r2MayHandle(clickOnR2, outside));
        // Even while pointer is over NEI, keyboard stays with NEI only because NEI screen is open.
        assertEquals(InputOwner.NEI, NeiInputPolicy.ownerOf(key(66, 'b'), overNei));
    }

    @Test
    void escapeIsLayeredThroughCompositionNeiThenR2() {
        NeiInputPolicy.Focus composing = new NeiInputPolicy.Focus(true, true, true, false, false, true);
        assertEquals(InputOwner.IME_COMPOSING, NeiInputPolicy.escapeOwner(composing, true, true));
        NeiInputPolicy.Focus search = NeiInputPolicy.Focus.available(true, false, false, false);
        assertEquals(InputOwner.NEI, NeiInputPolicy.escapeOwner(search, true, true));
        assertFalse(NeiInputPolicy.r2ConsumesEscape(search));
        NeiInputPolicy.Focus recipe = NeiInputPolicy.Focus.available(false, true, false, false);
        assertEquals(InputOwner.NEI, NeiInputPolicy.escapeOwner(recipe, true, false));
        NeiInputPolicy.Focus closed = new NeiInputPolicy.Focus(true, false, false, false, false, false);
        assertEquals(InputOwner.PAGE, NeiInputPolicy.escapeOwner(closed, true, false));
        assertTrue(NeiInputPolicy.r2ConsumesEscape(closed));
        assertEquals(InputOwner.PAGE, NeiInputPolicy.escapeOwner(NeiInputPolicy.Focus.none(), false, false));
        // An open NEI overlay without a focused widget or pointer over it does not swallow Esc.
        NeiInputPolicy.Focus openUnfocused = NeiInputPolicy.Focus.available(false, false, false, false);
        assertEquals(InputOwner.PAGE, NeiInputPolicy.escapeOwner(openUnfocused, true, false));
    }

    @Test
    void focusNormalizesStaleNeiFlagsWhenClosedOrUnavailableButKeepsImeFlag() {
        NeiInputPolicy.Focus unavailable = new NeiInputPolicy.Focus(false, true, true, true, true, true);
        assertFalse(unavailable.neiScreenOpen());
        assertFalse(unavailable.neiSearchFocused());
        assertFalse(unavailable.neiRecipeFocused());
        assertFalse(unavailable.pointerOverNei());
        assertTrue(unavailable.imeComposing());
        NeiInputPolicy.Focus closed = new NeiInputPolicy.Focus(true, false, true, true, true, false);
        assertFalse(closed.neiSearchFocused());
        assertFalse(closed.neiRecipeFocused());
        assertFalse(closed.pointerOverNei());
    }

    @Test
    void neiConsumerReplyClaimsNeiAndOtherwiseReturnsUnhandledWithActualOwner() {
        NeiInputPolicy.Focus search = NeiInputPolicy.Focus.available(true, false, false, false);
        NeiInputConsumer consumer = new NeiInputConsumer(() -> search);
        UiInputReply claimed = consumer.handle(InputOwner.NEI, key(66, 'b'), null);
        assertTrue(claimed.handled());
        assertEquals(InputOwner.NEI, claimed.owner());
        assertTrue(claimed.stopPropagation());
        assertTrue(claimed.blockWorld());
        assertFalse(claimed.capturePointer());
        assertFalse(claimed.requestTextFocus());

        NeiInputConsumer closedConsumer = new NeiInputConsumer(NeiInputPolicy.Focus::none);
        UiInputReply closedReply = closedConsumer.handle(InputOwner.NEI, key(66, 'b'), null);
        assertFalse(closedReply.handled());
        assertEquals(InputOwner.PAGE, closedReply.owner());
        assertFalse(closedReply.stopPropagation());
        assertFalse(closedReply.blockWorld());
    }
}
